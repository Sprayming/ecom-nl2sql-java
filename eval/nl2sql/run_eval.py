"""ecom-nl2sql-java 的 NL2SQL 评测入口（gold_only 模式）。

与 Python 版评测不同，这里的 gold SQL 直接校验 Java 语义模型依赖的 MySQL 宽表，
不依赖 LLM key，CI 可跑。产物字段与 evalgate 的 NL2SQL 适配器保持一致。

用法（在 ecom-nl2sql-java 目录下）：
    ../ecom-data-platform/.venv/bin/python eval/nl2sql/run_eval.py \
        --seed 42 --json-out eval/nl2sql/reports/latest.json

execution_accuracy 需要驱动 Java 会话接口与 LLM，本脚本暂不产出，统一写 null；
semantic_accuracy / semantic_coverage 同理保留键位，避免跨模式对比时字段消失。
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
from datetime import datetime, timezone
from pathlib import Path

import pymysql

ROOT = Path(__file__).resolve().parent
DATASET = ROOT / "evaluation_set.json"


def _connect():
    return pymysql.connect(
        host=os.getenv("RIDE_DB_HOST", "127.0.0.1"),
        port=int(os.getenv("RIDE_DB_PORT", "3306")),
        user=os.getenv("RIDE_DB_USER", "nl2sql_ro"),
        password=os.getenv("RIDE_DB_PASSWORD", "nl2sql_ro123"),
        database=os.getenv("RIDE_DB_NAME", "ecom_platform"),
        charset="utf8mb4",
    )


def _close_enough(actual, expected) -> bool:
    if actual is None or expected is None:
        return actual == expected
    if isinstance(expected, (int, float)):
        try:
            actual = float(actual)
        except (TypeError, ValueError):
            return False
        return abs(actual - float(expected)) <= max(1e-6, abs(float(expected)) * 1e-6)
    return str(actual) == str(expected)


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--seed", type=int, default=42)
    parser.add_argument("--json-out", required=True)
    args = parser.parse_args()

    raw = DATASET.read_text(encoding="utf-8")
    dataset = json.loads(raw)
    sha256 = hashlib.sha256(raw.encode("utf-8")).hexdigest()

    cases = []
    with _connect() as conn:
        for case in dataset["cases"]:
            # clarify / 拒写这类用例校验的是 plan 阶段行为，没有 gold_sql，gold_only 模式跳过
            if not case.get("gold_sql"):
                cases.append({
                    "case_id": case["case_id"],
                    "category": case.get("category"),
                    "question": case.get("question"),
                    "passed": False,
                    "skipped": True,
                    "pred_sql": None,
                    "actual": None,
                    "expected": case.get("expected"),
                    "error": None,
                })
                continue
            error = None
            actual = None
            try:
                with conn.cursor() as cur:
                    cur.execute(case["gold_sql"])
                    row = cur.fetchone()
                    actual = row[0] if row else None
            except Exception as exc:  # gold SQL 本身报错也要计入失败，而不是中断整轮评测
                error = str(exc)
            passed = error is None and _close_enough(actual, case.get("expected"))
            cases.append({
                "case_id": case["case_id"],
                "category": case.get("category"),
                "question": case.get("question"),
                "passed": passed,
                "skipped": False,
                "pred_sql": None,
                "actual": None if actual is None else float(actual),
                "expected": case.get("expected"),
                "error": error,
            })

    executed = [item for item in cases if not item.get("skipped")]
    passed_cnt = sum(1 for item in executed if item["passed"])
    report = {
        "generated_at": datetime.now(timezone.utc).isoformat(),
        "mode": "gold_only",
        "dataset": {
            "name": dataset.get("name", "ecommerce_nl2sql"),
            "version": dataset.get("version", "unknown"),
            "sha256": sha256,
            "cases": len(cases),
            "executed": len(executed),
            "skipped": len(cases) - len(executed),
        },
        "model": None,
        "config": {"seed": args.seed, "database": os.getenv("RIDE_DB_NAME", "ecom_platform")},
        "metrics": {
            "gold_pass_rate": passed_cnt / len(executed) if executed else 0.0,
            "execution_accuracy": None,
            "semantic_accuracy": None,
            "semantic_coverage": None,
        },
        "cases": cases,
    }

    out = Path(args.json_out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"gold_pass_rate={report['metrics']['gold_pass_rate']:.4f} "
          f"({passed_cnt}/{len(executed)}，跳过 {len(cases) - len(executed)} 条非取数用例) -> {out}")
    for item in cases:
        if item.get("skipped"):
            print(f"  SKIP {item['case_id']}: 无 gold_sql，属 plan 级用例，gold_only 模式不校验")
        elif not item["passed"]:
            print(f"  FAIL {item['case_id']}: actual={item['actual']} "
                  f"expected={item['expected']} error={item['error']}")
    return 0 if passed_cnt == len(executed) else 1


if __name__ == "__main__":
    raise SystemExit(main())
