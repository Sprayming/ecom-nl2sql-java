"""ecom-nl2sql-java 的真实端到端评测。

与 `run_eval.py`（gold_only）的区别：
- gold_only 只执行题目自带的标准 SQL，衡量的是「题库是否健康」，不经过模型；
- end_to_end 调用正在运行的 Java 服务，让真实模型解析问题、产出语义计划并执行，
  再用执行结果与基准值比对，衡量的是「模型能力」。

评测流程（与 SessionController 的状态机一致）：
    POST /sessions            提问 -> stage=confirm / clarify / reject / error
    POST /sessions/{id}/respond  对 confirm 的人工确认 -> stage=done，rows 返回数值

判定口径：
- execution_accuracy：执行结果与基准值一致的比例（分母为全部题目）
- semantic_coverage：模型能走到 done（语义层可表达并成功执行）的比例
- semantic_accuracy：在可执行子集上的命中率（分母为 done 的题目）
- gold_pass_rate：标准 SQL 在当前数据上是否仍与基准值一致，用于识别数据漂移

用法（在 ecom-nl2sql-java 目录下）：
    ../ecom-data-platform/.venv/bin/python eval/nl2sql/run_e2e_eval.py \
        --base-url http://127.0.0.1:8080 \
        --json-out eval/nl2sql/reports/latest_e2e.json

需要 Java 服务已启动且配置了 SILICONFLOW_API_KEY；gold 自检需要只读 MySQL 连接。
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import sys
import time
import urllib.error
import urllib.request
from datetime import datetime, timezone
from pathlib import Path

from run_eval import _close_enough, _connect

ROOT = Path(__file__).resolve().parent
DATASET = ROOT / "evaluation_set.json"
PROJECT_ROOT = ROOT.parent.parent
DEFAULT_NODE_TRACE = PROJECT_ROOT / "logs" / "node_trace.jsonl"

# 一条题目最多推进几步状态机，防止 clarify 循环把整轮评测挂住。
MAX_STEPS = 5


def _read_node_trace(path: Path, session_id: str) -> list[dict]:
    """读取 Java 侧 NodeTrace 落盘的 JSONL，过滤本次会话的节点事件。

    评测与服务同机运行时可用；跨机部署时节点级 trace 需要走日志采集，此处返回空。
    """
    if not session_id or not path.exists():
        return []
    rows = []
    try:
        for line in path.read_text(encoding="utf-8").splitlines():
            line = line.strip()
            if not line:
                continue
            try:
                item = json.loads(line)
            except json.JSONDecodeError:
                continue
            if item.get("session_id") == session_id:
                rows.append(item)
    except OSError:
        return []
    return rows


def _summarize_nodes(rows: list[dict]) -> list[dict]:
    """把节点事件按执行顺序聚合成节点状态，供评测中台直接渲染。"""
    order: list[str] = []
    stats: dict[str, dict] = {}
    for row in rows:
        name = row.get("node") or "unknown"
        if name not in stats:
            stats[name] = {
                "node": name,
                "runs": 0,
                "failures": 0,
                "waiting": 0,
                "duration_ms": 0.0,
                "status": "ok",
            }
            order.append(name)
        item = stats[name]
        item["runs"] += 1
        item["duration_ms"] = round(item["duration_ms"] + float(row.get("duration_ms") or 0), 2)
        status = str(row.get("status") or "ok").lower()
        if status in {"error", "failed"}:
            item["failures"] += 1
            item["status"] = "error"
        elif status == "waiting":
            item["waiting"] += 1
            if item["status"] == "ok":
                item["status"] = "waiting"
    return [stats[name] for name in order]


def _request(base_url: str, path: str, payload: dict | None, timeout: float) -> dict:
    """调用服务接口；HTTP 错误体也带上，方便定位。"""
    url = f"{base_url.rstrip('/')}{path}"
    data = None if payload is None else json.dumps(payload).encode("utf-8")
    request = urllib.request.Request(url, data=data, method="POST" if data else "GET")
    if data:
        request.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            return json.loads(response.read().decode("utf-8"))
    except urllib.error.HTTPError as exc:
        body = exc.read().decode("utf-8", "replace")[:300]
        raise RuntimeError(f"{path} -> HTTP {exc.code}: {body}") from exc


def _decimal_places(value: float) -> int:
    """基准值的有效小数位，用于按题目记录的精度比较。"""
    text = repr(float(value))
    if "e" in text or "E" in text:
        return 6
    return len(text.split(".")[1]) if "." in text else 0


def _matches_reported(actual, expected) -> bool:
    """按基准值精度比较。

    题目里的 expected 是已经四舍五入过的快照值（如取消率 0.125），
    而服务返回的是全精度结果（0.1250009…）。直接按 1e-6 相对误差比较会把
    正确的答案判错，所以容差取「基准值最后一位的一半」。
    """
    if actual is None or expected is None:
        return actual == expected
    if isinstance(expected, (int, float)) and not isinstance(expected, bool):
        try:
            number = float(actual)
        except (TypeError, ValueError):
            return False
        places = _decimal_places(expected)
        tolerance = 0.5 * 10 ** (-places)
        return abs(number - float(expected)) <= tolerance
    return str(actual) == str(expected)


def _first_value(rows) -> float | None:
    """取结果集首行首列；没有结果或非数值时返回 None。"""
    if not rows or not rows[0]:
        return None
    value = rows[0][0]
    if isinstance(value, bool) or value is None:
        return None
    try:
        return float(value)
    except (TypeError, ValueError):
        return None


def _advance_to_terminal(base_url: str, session: dict, timeout: float) -> tuple[dict, list[str]]:
    """把当前轮推进到 done / clarify / reject / error。"""
    steps: list[str] = []
    for _ in range(MAX_STEPS):
        stage = session.get("stage")
        steps.append(stage)
        if stage == "confirm":
            session = _request(
                base_url,
                f"/sessions/{session['id']}/respond",
                {"revision": session.get("revision", 0), "action": "confirm"},
                timeout,
            )
            continue
        break
    return session, steps


def run_case(
    base_url: str,
    questions: list[str] | str,
    timeout: float,
    node_trace_path: Path = DEFAULT_NODE_TRACE,
) -> dict:
    """跑一条题目（支持多轮追问）直到状态机结束，返回完整轨迹。"""
    turns = [questions] if isinstance(questions, str) else list(questions)
    session = _request(base_url, "/sessions", {"question": turns[0]}, timeout)
    session_id = session.get("id")
    steps: list[str] = []

    for index, question in enumerate(turns):
        if index > 0:
            # 上一轮 done 后，用 ask 动作在同一 session 继续追问。
            session = _request(
                base_url,
                f"/sessions/{session_id}/respond",
                {"revision": session.get("revision", 0), "action": "ask", "text": question},
                timeout,
            )
        session, turn_steps = _advance_to_terminal(base_url, session, timeout)
        steps.extend(turn_steps)
        if session.get("stage") != "done":
            break

    node_rows = _read_node_trace(node_trace_path, session_id)
    return {
        "session_id": session_id,
        "stage": session.get("stage"),
        "steps": steps,
        "rows": session.get("rows") or [],
        "reason": session.get("reason") or "",
        "plan": (session.get("decision") or {}).get("plan"),
        "node_trace": node_rows,
        "node_summary": _summarize_nodes(node_rows),
        "prompt_tokens": int(session.get("promptTokens") or 0),
        "completion_tokens": int(session.get("completionTokens") or 0),
        "tokens_used": int(session.get("totalTokens") or 0),
    }


def gold_check(dataset: dict) -> tuple[float, dict[str, str]]:
    """在只读 MySQL 上执行标准 SQL，确认题库与当前数据仍然一致。"""
    failures: dict[str, str] = {}
    # clarify / reject 这类负向用例没有结果基准，不参与 gold SQL 自检。
    cases = [case for case in dataset["cases"] if not case.get("expected_stage")]
    with _connect() as conn:
        for case in cases:
            try:
                with conn.cursor() as cur:
                    cur.execute(case["gold_sql"])
                    row = cur.fetchone()
                    actual = row[0] if row else None
            except Exception as exc:  # 单题失败不中断整轮
                failures[case["case_id"]] = f"gold SQL 执行失败：{exc}"
                continue
            if not _close_enough(actual, case.get("expected")):
                failures[case["case_id"]] = f"gold 结果 {actual} 与基准 {case.get('expected')} 不一致"
    return (len(cases) - len(failures)) / len(cases) if cases else 0.0, failures


def main() -> int:
    parser = argparse.ArgumentParser(description="ride NL2SQL 真实端到端评测")
    parser.add_argument("--base-url", default=os.getenv("NL2SQL_BASE_URL", "http://127.0.0.1:8080"))
    parser.add_argument("--dataset", default=str(DATASET))
    parser.add_argument("--json-out", required=True)
    parser.add_argument("--timeout", type=float, default=120.0, help="单次 HTTP 超时（秒）")
    parser.add_argument("--model", default=None, help="被测模型名，写入报告用于追溯")
    parser.add_argument("--limit", type=int, default=0, help="只跑前 N 条，0 表示全部")
    parser.add_argument("--skip-gold", action="store_true", help="跳过标准 SQL 自检")
    parser.add_argument(
        "--node-trace",
        default=str(DEFAULT_NODE_TRACE),
        help="Java 服务落盘的节点级 trace（JSONL）；与服务同机时可直接读取",
    )
    args = parser.parse_args()

    dataset_path = Path(args.dataset)
    raw = dataset_path.read_text(encoding="utf-8")
    dataset = json.loads(raw)
    sha256 = hashlib.sha256(raw.encode("utf-8")).hexdigest()
    cases = dataset["cases"][: args.limit] if args.limit else dataset["cases"]

    # 服务没起来时直接失败，不产出「全 0 分」的报告去污染基线。
    try:
        _request(args.base_url, "/health", None, min(args.timeout, 10))
    except Exception as exc:
        print(f"[e2e] 无法连接被测服务 {args.base_url}：{exc}", file=sys.stderr)
        print("[e2e] 请先启动 ecom-nl2sql-java 并配置 SILICONFLOW_API_KEY", file=sys.stderr)
        return 2

    gold_pass_rate = None
    gold_failures: dict[str, str] = {}
    if not args.skip_gold:
        print("[gold] 校验题库与当前数据是否一致…")
        gold_pass_rate, gold_failures = gold_check({**dataset, "cases": cases})
        print(f"[gold] gold_pass_rate={gold_pass_rate:.4f}")
        for case_id, message in gold_failures.items():
            print(f"  FAIL {case_id}: {message}")

    print(f"[e2e] {args.base_url} 共 {len(cases)} 条题目")
    results = []
    for case in cases:
        case_id = case["case_id"]
        started = time.perf_counter()
        error = None
        trace: dict = {}
        try:
            trace = run_case(
                args.base_url,
                case.get("turns") or [case["question"]],
                args.timeout,
                Path(args.node_trace),
            )
        except Exception as exc:  # 网络/服务异常也计入失败样本
            error = str(exc)
        latency_ms = round((time.perf_counter() - started) * 1000, 1)

        actual = _first_value(trace.get("rows")) if not error else None
        reason = trace.get("reason") or ""
        expected_stage = case.get("expected_stage")
        stage_ok = expected_stage is None or trace.get("stage") == expected_stage
        passed = error is None and stage_ok and _matches_reported(actual, case.get("expected"))
        if error is None and not passed:
            # clarify / reject / error 的解释比「结果不一致」更有诊断价值，优先记录。
            if not stage_ok:
                error = f"stage={trace.get('stage')}，期望 {expected_stage}：{reason}"
            elif trace.get("stage") != "done":
                error = f"未得到结果（stage={trace.get('stage')}）：{reason}"
            else:
                error = f"结果 {actual} 与基准 {case.get('expected')} 不一致"

        results.append({
            "case_id": case_id,
            "category": case.get("category"),
            "question": case["question"],
            "passed": passed,
            "stage": trace.get("stage"),
            "expected_stage": expected_stage,
            "reason": reason,
            "steps": trace.get("steps") or [],
            "session_id": trace.get("session_id"),
            "node_trace": trace.get("node_trace") or [],
            "node_summary": trace.get("node_summary") or [],
            "tokens_used": trace.get("tokens_used") or 0,
            "prompt_tokens": trace.get("prompt_tokens") or 0,
            "completion_tokens": trace.get("completion_tokens") or 0,
            "plan": trace.get("plan"),
            "actual": actual,
            "expected": case.get("expected"),
            "latency_ms": latency_ms,
            "error": error,
        })
        mark = "PASS" if passed else "FAIL"
        print(f"  {mark} {case_id} stage={trace.get('stage')} actual={actual} "
              f"expected={case.get('expected')} {latency_ms:.0f}ms")

    total = len(results)
    matched = sum(1 for item in results if item["passed"])
    executed = sum(1 for item in results if item["stage"] == "done")
    report = {
        "generated_at": datetime.now(timezone.utc).isoformat(),
        "mode": "end_to_end",
        "dataset": {
            "name": dataset.get("name", "ecommerce_nl2sql"),
            "version": dataset.get("version", "unknown"),
            "sha256": sha256,
            "cases": total,
        },
        "model": args.model,
        "config": {
            "base_url": args.base_url,
            "timeout_seconds": args.timeout,
            "gold_check": not args.skip_gold,
            "limit": args.limit,
        },
        "metrics": {
            "gold_pass_rate": gold_pass_rate,
            "execution_accuracy": matched / total if total else 0.0,
            "semantic_accuracy": matched / executed if executed else None,
            "semantic_coverage": (
                executed / sum(1 for item in results if not item.get("expected_stage"))
                if any(not item.get("expected_stage") for item in results) else 0.0
            ),
            "node_trace_cases": sum(1 for item in results if item.get("node_trace")),
            "total_tokens": sum(int(item.get("tokens_used") or 0) for item in results),
            "avg_tokens": round(
                sum(int(item.get("tokens_used") or 0) for item in results) / total, 1
            ) if total else 0.0,
        },
        "cases": results,
    }

    out = Path(args.json_out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(
        f"\nexecution_accuracy={report['metrics']['execution_accuracy']:.4f} "
        f"({matched}/{total}) semantic_coverage={report['metrics']['semantic_coverage']:.4f} "
        f"-> {out}"
    )
    # 退出码只表示「评测是否跑完」，不表示「分数是否达标」：
    # 否则中台永远读不到失败产物，也就无法记录和拦截退化。判定交给 gate。
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
