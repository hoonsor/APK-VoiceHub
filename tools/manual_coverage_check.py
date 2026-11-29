#!/usr/bin/env python3
"""使用說明書收錄檢查（只用標準函式庫）。

確保 docs/manual/MANUAL.md 收錄了「所有開放 Hoonsor Agent API 的 APP」與「它們的每個動作」。
規則見 docs/AGENT_PROTOCOL.md「說明書」一節；說明書格式見 MANUAL.md 開頭的撰寫規則。

用法：
  python tools/manual_coverage_check.py --github hoonsor
      列出 GitHub 上 hoonsor 的所有 APK-* repo（含私有），讀各自預設分支的 docs/agent-manifest.json 比對
      （CI 每天跑一次）。token 依序讀環境變數：
        MANUAL_CHECK_TOKEN  專用的唯讀 fine-grained PAT（CI 的 Secret）。讀不到私有 repo 時直接失敗
        GITHUB_TOKEN、GH_TOKEN  一般 token（本機可用 gh auth token）。不能列私有 repo 時退回只比對公開 repo並警告
      沒有任何 token 時只比對公開 repo 並警告。
  python tools/manual_coverage_check.py --local D:\\dev
      讀本機資料夾底下各專案的 docs/agent-manifest.json（開發時用，不連網）

一律也會檢查本 repo 的 docs/agent-manifest.json（內建動作，說明書裡的套件代號是 voicehub）。

結束碼：0＝全部收錄；1＝有沒收錄的 APP 或動作、或標了已不存在的動作；2＝用法、檔案或 token 錯誤。
"""
from __future__ import annotations

import json
import os
import re
import sys
import urllib.error
import urllib.parse
import urllib.request
from collections.abc import Callable, Iterator, Mapping
from pathlib import Path

SELF = "voicehub"
SELF_REPO = "APK-VoiceHub"
API = "https://api.github.com"
RAW = "https://raw.githubusercontent.com"
MANIFEST_PATH = "docs/agent-manifest.json"
DEDICATED_TOKEN = "MANUAL_CHECK_TOKEN"
TOKEN_SETUP_HINT = "建立方式見 docs/AGENT_PROTOCOL.md 第 6 節「說明書收錄檢查的 token」"
ROOT = Path(__file__).resolve().parent.parent
MANUAL = ROOT / "docs" / "manual" / "MANUAL.md"
SELF_MANIFEST = ROOT / "docs" / "agent-manifest.json"

ACTION_TAG = re.compile(r"^<!--\s*action:\s*([A-Za-z0-9_.]+):([a-z0-9_]+)\s*-->$")
APP_TAG = re.compile(r"^<!--\s*app:\s*([A-Za-z0-9_.]+)\s*-->$")


def parse_manual(text: str) -> tuple[set[str], set[tuple[str, str]]]:
    """回傳（有章節的 APP 套件名、收錄的 (套件名, 動作名)）。多行 HTML 註解裡的內容不算。"""
    apps: set[str] = set()
    actions: set[tuple[str, str]] = set()
    in_comment = False
    for raw in text.splitlines():
        line = raw.strip()
        if in_comment:
            if "-->" in line:
                in_comment = False
            continue
        if line.startswith("<!--"):
            if m := ACTION_TAG.match(line):
                actions.add((m.group(1), m.group(2)))
            elif m := APP_TAG.match(line):
                apps.add(m.group(1))
            elif "-->" not in line:
                in_comment = True
    return apps, actions


def base_package(pkg: str) -> str:
    return pkg[:-4] if pkg.endswith(".lab") else pkg


def check(apps: set[str], actions: set[tuple[str, str]], manifests: dict[str, dict]) -> list[str]:
    """manifests：{來源名稱: manifest}；內建動作的來源用 SELF。回傳問題清單（空＝通過）。"""
    problems: list[str] = []
    for source, m in sorted(manifests.items()):
        pkg = SELF if source == SELF else base_package(m.get("package") or "")
        if not pkg:
            problems.append(f"{source}：manifest 沒有 package 欄位")
            continue
        app_name = m.get("app") or pkg
        live = {a["name"] for a in m.get("actions", []) if "name" in a and not a.get("deprecated")}
        all_names = {a["name"] for a in m.get("actions", []) if "name" in a}
        if pkg != SELF and pkg not in apps:
            problems.append(f"缺少 APP 章節：{app_name}（{source}），請在 MANUAL.md 新增一章並在標題下一行加 <!-- app: {pkg} -->")
        for name in sorted(live):
            if (pkg, name) not in actions:
                problems.append(f"缺少動作：{app_name} 的 {name}，請新增一節並加 <!-- action: {pkg}:{name} -->")
        for tagged_pkg, name in sorted(actions):
            if tagged_pkg == pkg and name not in all_names:
                problems.append(f"說明書標了已不存在的動作：{pkg}:{name}（{source}），請刪除或改名那一節")
    return problems


class SetupError(Exception):
    """token 或權限設定有問題（結束碼 2）。"""


# fetch(url, token, raw) -> 內容；404 回傳 None，其他 HTTP 錯誤丟 urllib.error.HTTPError
Fetch = Callable[[str, "str | None", bool], "bytes | None"]
Log = Callable[[str], None]


def resolve_token(env: Mapping[str, str]) -> tuple[str | None, bool]:
    """回傳（token, 是否為專用 token）。空字串視為沒設定（CI 沒設 Secret 時會是空字串）。"""
    for name in (DEDICATED_TOKEN, "GITHUB_TOKEN", "GH_TOKEN"):
        value = (env.get(name) or "").strip()
        if value:
            return value, name == DEDICATED_TOKEN
    return None, False


def http_get(url: str, token: str | None = None, raw: bool = False) -> bytes | None:
    """token 只會送到 api.github.com，不會送到 raw.githubusercontent.com。"""
    req = urllib.request.Request(url, headers={"User-Agent": "voicehub-manual-check"})
    if url.startswith(API + "/"):
        req.add_header("Accept", "application/vnd.github.raw+json" if raw else "application/vnd.github+json")
        req.add_header("X-GitHub-Api-Version", "2022-11-28")
        if token:
            req.add_header("Authorization", f"Bearer {token}")
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            return r.read()
    except urllib.error.HTTPError as e:
        if e.code == 404:
            return None
        raise


def _paged(fetch: Fetch, url: str, token: str | None) -> Iterator[dict]:
    sep = "&" if "?" in url else "?"
    page = 1
    while True:
        items = json.loads(fetch(f"{url}{sep}per_page=100&page={page}", token, False) or b"[]")
        yield from items
        if len(items) < 100:
            return
        page += 1


def list_repos(owner: str, token: str | None, dedicated: bool, fetch: Fetch, log: Log) -> tuple[list[dict], bool, str | None]:
    """回傳（repo 清單, 是否含私有 repo, 之後讀 manifest 要用的 token）。

    有 token 而且 token 的帳號就是 owner → user/repos?affiliation=owner（含私有）。
    其他情況退回 users/{owner}/repos（只有公開）；專用 token 退回時直接失敗，避免私有 repo 被默默跳過。
    """
    if token:
        try:
            me = json.loads(fetch(f"{API}/user", token, False) or b"{}")
            login = me.get("login") or ""
            reason = None if login.lower() == owner.lower() else f"token 的帳號是 {login or '（不明）'}，不是 {owner}"
        except urllib.error.HTTPError as e:
            # 401＝token 無效或過期；403＝token 不能查帳號（例：Actions 的 github.token 只能存取本 repo）
            reason = f"token {'無效或已過期' if e.code == 401 else '不能列出帳號的 repo'}（HTTP {e.code}）"
            if e.code == 401:
                token = None
        if reason is None:
            url = f"{API}/user/repos?affiliation=owner&visibility=all"
            repos = [r for r in _paged(fetch, url, token) if ((r.get("owner") or {}).get("login") or "").lower() == owner.lower()]
            return repos, True, token
        if dedicated:
            raise SetupError(f"{DEDICATED_TOKEN} 無法列出 {owner} 的私有 repo：{reason}。請重新產生 token 並更新 Secret，{TOKEN_SETUP_HINT}")
        log(f"::warning::{reason}，這次只比對公開 repo（私有的 APK-* 不會被檢查）。{TOKEN_SETUP_HINT}")
    else:
        log(f"::warning::沒有 token，這次只比對公開 repo（私有的 APK-* 不會被檢查）。{TOKEN_SETUP_HINT}")
    return list(_paged(fetch, f"{API}/users/{owner}/repos?type=owner", token)), False, token


def github_manifests(owner: str, env: Mapping[str, str] | None = None, fetch: Fetch | None = None, log: Log = print) -> dict[str, dict]:
    fetch = fetch or http_get
    token, dedicated = resolve_token(os.environ if env is None else env)
    repos, with_private, token = list_repos(owner, token, dedicated, fetch, log)
    out: dict[str, dict] = {}
    no_manifest: list[str] = []
    private_count = 0
    for repo in repos:
        name = repo.get("name", "")
        if not name.startswith("APK-") or name == SELF_REPO or repo.get("archived"):
            continue
        branch = repo.get("default_branch") or "main"
        try:
            if with_private:  # contents API 加 token，私有 repo 才讀得到
                url = f"{API}/repos/{owner}/{name}/contents/{MANIFEST_PATH}?ref={urllib.parse.quote(branch, safe='')}"
                data = fetch(url, token, True)
            else:
                data = fetch(f"{RAW}/{owner}/{name}/{urllib.parse.quote(branch)}/{MANIFEST_PATH}", None, False)
        except urllib.error.HTTPError as e:
            raise SetupError(f"讀不到 {owner}/{name} 的 {MANIFEST_PATH}（HTTP {e.code}）：token 需要這個 repo 的 Contents: read。{TOKEN_SETUP_HINT}") from e
        if data is None:  # 沒有 manifest＝還沒規劃語音控制，不用收錄
            no_manifest.append(name)
            continue
        out[f"{owner}/{name}"] = json.loads(data.decode("utf-8"))
        private_count += bool(repo.get("private"))
    scope = f"{owner} 的全部 repo（含私有；有 manifest 的私有 repo {private_count} 個）" if with_private else f"{owner} 的公開 repo"
    log(f"範圍：{scope}")
    if no_manifest:
        log("沒有 manifest（不用收錄）：" + "、".join(sorted(no_manifest)))
    return out


def local_manifests(folder: Path) -> dict[str, dict]:
    out: dict[str, dict] = {}
    for f in sorted(folder.glob("*/docs/agent-manifest.json")):
        if f.resolve() == SELF_MANIFEST.resolve():
            continue
        out[f.parent.parent.name] = json.loads(f.read_text(encoding="utf-8"))
    return out


def main(argv: list[str]) -> int:
    if len(argv) != 2 or argv[0] not in ("--github", "--local"):
        print(__doc__)
        return 2
    try:
        apps, actions = parse_manual(MANUAL.read_text(encoding="utf-8"))
        manifests = {SELF: json.loads(SELF_MANIFEST.read_text(encoding="utf-8"))}
        manifests.update(github_manifests(argv[1]) if argv[0] == "--github" else local_manifests(Path(argv[1])))
    except SetupError as e:
        print(f"::error::{e}")
        return 2
    except (OSError, ValueError) as e:
        print(f"讀取失敗：{e}")
        return 2

    problems = check(apps, actions, manifests)
    print(f"比對 {len(manifests)} 份 manifest：" + "、".join(sorted(manifests)))
    if problems:
        print(f"::error::使用說明書缺 {len(problems)} 項，請更新 docs/manual/MANUAL.md")
        for p in problems:
            print(f"::error::{p}")
        return 1
    print(f"說明書已收錄全部動作（{len(actions)} 節）")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
