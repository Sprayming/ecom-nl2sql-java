"""把 MySQL ecom_platform 的三张规则宽表同步到本地 SQLite 副本 data/ecom_platform.db。

单测（DatabaseLessonTest / WorkflowTest）默认连本地 SQLite 副本离线跑，
所以新增 ads_goods_city_day / ads_mall_category_day / ads_card_refund_city_day 后
需要执行一次本脚本，保证副本表结构与数据与 MySQL 一致。

用法（在 ecom-nl2sql-java 目录下）：
    python3 eval/nl2sql/sync_sqlite.py
"""

from __future__ import annotations

import os
import sqlite3
from pathlib import Path

import pymysql

ROOT = Path(__file__).resolve().parents[2]
DB_PATH = ROOT / "data" / "ecom_platform.db"

TABLES = {
    "ads_goods_city_day": (
        """CREATE TABLE ads_goods_city_day (
            dt             TEXT NOT NULL,
            brand          TEXT NOT NULL,
            city_name      TEXT NOT NULL,
            category       TEXT NOT NULL,
            sub_category   TEXT NOT NULL,
            freight_zone   TEXT NOT NULL,
            order_cnt      INTEGER NOT NULL,
            goods_amount   REAL NOT NULL,
            freight_amount REAL NOT NULL,
            gmv            REAL NOT NULL,
            refund_orders  INTEGER NOT NULL,
            refund_amount  REAL NOT NULL,
            buyers         INTEGER NOT NULL,
            avg_order_amount REAL NOT NULL,
            avg_freight    REAL NOT NULL,
            freight_ratio  REAL NOT NULL,
            refund_rate    REAL NOT NULL,
            PRIMARY KEY (dt, brand, city_name, category, sub_category, freight_zone)
        )""",
        ["dt", "brand", "city_name", "category", "sub_category", "freight_zone", "order_cnt",
         "goods_amount", "freight_amount", "gmv", "refund_orders", "refund_amount", "buyers",
         "avg_order_amount", "avg_freight", "freight_ratio", "refund_rate"],
    ),
    "ads_mall_category_day": (
        """CREATE TABLE ads_mall_category_day (
            dt             TEXT NOT NULL,
            brand          TEXT NOT NULL,
            city_name      TEXT NOT NULL,
            category       TEXT NOT NULL,
            order_cnt      REAL NOT NULL,
            gmv            REAL NOT NULL,
            freight_income REAL NOT NULL,
            refund_orders  REAL NOT NULL,
            refund_amount  REAL NOT NULL,
            buyers         REAL NOT NULL,
            mall_gmv       REAL NOT NULL,
            PRIMARY KEY (dt, brand, city_name, category)
        )""",
        ["dt", "brand", "city_name", "category", "order_cnt", "gmv", "freight_income",
         "refund_orders", "refund_amount", "buyers", "mall_gmv"],
    ),
    "ads_card_refund_city_day": (
        """CREATE TABLE ads_card_refund_city_day (
            dt                  TEXT NOT NULL,
            brand               TEXT NOT NULL,
            city_name           TEXT NOT NULL,
            apply_cnt           INTEGER NOT NULL,
            approved_cnt        INTEGER NOT NULL,
            rejected_cnt        INTEGER NOT NULL,
            rejected_redeem_cnt INTEGER NOT NULL,
            apply_amount        REAL NOT NULL,
            refund_amount       REAL NOT NULL,
            approve_rate        REAL NOT NULL,
            redeem_reject_rate  REAL NOT NULL,
            PRIMARY KEY (dt, brand, city_name)
        )""",
        ["dt", "brand", "city_name", "apply_cnt", "approved_cnt", "rejected_cnt",
         "rejected_redeem_cnt", "apply_amount", "refund_amount", "approve_rate",
         "redeem_reject_rate"],
    ),
}


def main() -> int:
    mysql = pymysql.connect(
        host=os.getenv("RIDE_DB_HOST", "127.0.0.1"),
        port=int(os.getenv("RIDE_DB_PORT", "3306")),
        user=os.getenv("RIDE_DB_USER", "nl2sql_ro"),
        password=os.getenv("RIDE_DB_PASSWORD", "nl2sql_ro123"),
        database=os.getenv("RIDE_DB_NAME", "ecom_platform"),
        charset="utf8mb4",
    )
    sqlite = sqlite3.connect(DB_PATH)
    try:
        for table, (ddl, columns) in TABLES.items():
            sqlite.execute(f"DROP TABLE IF EXISTS {table}")
            sqlite.execute(ddl)
            with mysql.cursor() as cur:
                cur.execute(f"SELECT {', '.join(columns)} FROM {table}")
                rows = [tuple(None if value is None else value for value in row) for row in cur.fetchall()]
            placeholders = ",".join("?" * len(columns))
            sqlite.executemany(f"INSERT INTO {table} VALUES ({placeholders})", rows)
            print(f"{table}: {len(rows)} 行")
        sqlite.commit()
    finally:
        sqlite.close()
        mysql.close()
    print(f"已同步到 {DB_PATH}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
