"""manual_coverage_check 的單元測試（不連網）：python -m unittest discover -s tools"""
import io
import json
import unittest
import urllib.error
from contextlib import redirect_stdout
from unittest import mock

import manual_coverage_check as mcc
from manual_coverage_check import API, MANUAL, RAW, SELF, SetupError, check, github_manifests, parse_manual, resolve_token


def manifest(pkg, *names, deprecated=()):
    return {"package": pkg, "app": pkg, "actions": [{"name": n, **({"deprecated": True} if n in deprecated else {})} for n in names]}


MD = """
# 照片
<!-- app: com.photo -->
## 列出
<!-- action: com.photo:photo_list -->
- 「列出照片」
<!--
<!-- action: com.photo:in_comment -->
-->
## 內建
<!-- action: voicehub:flashlight_set -->
"""


class ParseTest(unittest.TestCase):
    def test_parse(self):
        apps, actions = parse_manual(MD)
        self.assertEqual({"com.photo"}, apps)
        self.assertEqual({("com.photo", "photo_list"), (SELF, "flashlight_set")}, actions)


class CheckTest(unittest.TestCase):
    def setUp(self):
        self.apps, self.actions = parse_manual(MD)

    def test_all_covered(self):
        ms = {SELF: manifest("tw.hoonsor.voicehub", "flashlight_set"), "o/APK-Photo": manifest("com.photo", "photo_list")}
        self.assertEqual([], check(self.apps, self.actions, ms))

    def test_lab_package_counts_as_same_app(self):
        self.assertEqual([], check(self.apps, self.actions, {"x": manifest("com.photo.lab", "photo_list")}))

    def test_missing_action(self):
        p = check(self.apps, self.actions, {"o/APK-Photo": manifest("com.photo", "photo_list", "album_list")})
        self.assertEqual(1, len(p))
        self.assertIn("album_list", p[0])

    def test_deprecated_action_not_required(self):
        self.assertEqual([], check(self.apps, self.actions, {"x": manifest("com.photo", "photo_list", "old", deprecated=("old",))}))

    def test_missing_app_chapter(self):
        p = check(self.apps, self.actions, {"o/APK-New": manifest("com.new", "thing_list")})
        self.assertTrue(any("缺少 APP 章節" in x for x in p))
        self.assertTrue(any("thing_list" in x for x in p))

    def test_stale_tag(self):
        p = check(self.apps, self.actions, {SELF: manifest("tw.hoonsor.voicehub")})
        self.assertTrue(any("已不存在" in x and "flashlight_set" in x for x in p))


OWNER = "hoonsor"
USER_REPOS = f"{API}/user/repos?affiliation=owner&visibility=all&per_page=100&page=1"
PUBLIC_REPOS = f"{API}/users/{OWNER}/repos?type=owner&per_page=100&page=1"


def repo(name, private=False, archived=False, owner=OWNER, branch="main"):
    return {"name": name, "private": private, "archived": archived, "default_branch": branch, "owner": {"login": owner}}


def contents_url(name, branch="main"):
    return f"{API}/repos/{OWNER}/{name}/contents/docs/agent-manifest.json?ref={branch}"


def raw_url(name, branch="main"):
    return f"{RAW}/{OWNER}/{name}/{branch}/docs/agent-manifest.json"


class FakeGitHub:
    """假的 fetch：routes 的值是 bytes／dict／list（回傳 JSON）、None（404）或 int（丟 HTTPError）。沒登記的網址當成 404。"""

    def __init__(self, routes):
        self.routes = routes
        self.calls = []

    def __call__(self, url, token, raw):
        self.calls.append((url, token, raw))
        value = self.routes.get(url)
        if isinstance(value, int):
            raise urllib.error.HTTPError(url, value, "error", {}, None)
        if isinstance(value, (dict, list)):
            return json.dumps(value).encode("utf-8")
        return value

    def urls(self):
        return [c[0] for c in self.calls]


PHOTO = json.dumps(manifest("com.photo", "photo_list")).encode("utf-8")
GESTURE = json.dumps(manifest("com.gesture", "gesture_run")).encode("utf-8")


class ResolveTokenTest(unittest.TestCase):
    def test_dedicated_token_first(self):
        self.assertEqual(("ded", True), resolve_token({"MANUAL_CHECK_TOKEN": "ded", "GITHUB_TOKEN": "gh"}))

    def test_empty_secret_falls_back(self):
        # CI 沒設 Secret 時 ${{ secrets.X }} 是空字串
        self.assertEqual(("gh", False), resolve_token({"MANUAL_CHECK_TOKEN": "  ", "GITHUB_TOKEN": "gh"}))
        self.assertEqual(("cli", False), resolve_token({"GH_TOKEN": "cli"}))

    def test_no_token(self):
        self.assertEqual((None, False), resolve_token({}))


class GithubManifestsTest(unittest.TestCase):
    def run_check(self, routes, env):
        fake = FakeGitHub(routes)
        logs = []
        out = github_manifests(OWNER, env=env, fetch=fake, log=logs.append)
        return out, fake, logs

    def test_private_repos_with_owner_token(self):
        routes = {
            f"{API}/user": {"login": "Hoonsor"},
            USER_REPOS: [
                repo("APK-GestureBox", private=True),
                repo("APK-Photo"),
                repo("APK-VoiceHub"),  # 本 repo 另外讀
                repo("APK-Old", archived=True),
                repo("Other-Project", private=True),
                repo("APK-Draft", private=True),  # 沒有 manifest
                repo("APK-Forked", owner="someone"),
            ],
            contents_url("APK-GestureBox"): GESTURE,
            contents_url("APK-Photo"): PHOTO,
        }
        out, fake, logs = self.run_check(routes, {"MANUAL_CHECK_TOKEN": "t"})
        self.assertEqual({"hoonsor/APK-GestureBox", "hoonsor/APK-Photo"}, set(out))
        self.assertEqual("com.gesture", out["hoonsor/APK-GestureBox"]["package"])
        # manifest 走 contents API、帶 token、要 raw 內容；不碰 raw.githubusercontent.com
        self.assertIn((contents_url("APK-GestureBox"), "t", True), fake.calls)
        self.assertFalse(any(u.startswith(RAW) for u in fake.urls()))
        self.assertNotIn(contents_url("APK-Old"), fake.urls())
        self.assertNotIn(contents_url("APK-VoiceHub"), fake.urls())
        self.assertFalse(any("::warning::" in x for x in logs))
        self.assertTrue(any("含私有" in x and "1 個" in x for x in logs))
        self.assertTrue(any("APK-Draft" in x for x in logs))

    def test_branch_name_is_quoted(self):
        routes = {
            f"{API}/user": {"login": OWNER},
            USER_REPOS: [repo("APK-Photo", branch="dev/x")],
            contents_url("APK-Photo", "dev%2Fx"): PHOTO,
        }
        out, _, _ = self.run_check(routes, {"GH_TOKEN": "t"})
        self.assertEqual({"hoonsor/APK-Photo"}, set(out))

    def test_pagination(self):
        page1 = [repo(f"X-{i}") for i in range(99)] + [repo("APK-Photo")]
        routes = {
            f"{API}/user": {"login": OWNER},
            USER_REPOS: page1,
            USER_REPOS.removesuffix("&page=1") + "&page=2": [repo("APK-GestureBox", private=True)],
            contents_url("APK-Photo"): PHOTO,
            contents_url("APK-GestureBox"): GESTURE,
        }
        out, _, _ = self.run_check(routes, {"GH_TOKEN": "t"})
        self.assertEqual({"hoonsor/APK-Photo", "hoonsor/APK-GestureBox"}, set(out))

    def test_no_token_public_only_with_warning(self):
        routes = {PUBLIC_REPOS: [repo("APK-Photo")], raw_url("APK-Photo"): PHOTO}
        out, fake, logs = self.run_check(routes, {})
        self.assertEqual({"hoonsor/APK-Photo"}, set(out))
        self.assertNotIn(f"{API}/user", fake.urls())
        self.assertTrue(all(token is None for _, token, _ in fake.calls))
        self.assertTrue(any(x.startswith("::warning::") and "公開" in x for x in logs))

    def test_actions_token_403_falls_back(self):
        # Actions 的 github.token 查 /user 會 403：退回公開 repo，token 留著避免 API 次數限制，但不送到 raw
        routes = {f"{API}/user": 403, PUBLIC_REPOS: [repo("APK-Photo")], raw_url("APK-Photo"): PHOTO}
        out, fake, logs = self.run_check(routes, {"GITHUB_TOKEN": "actions"})
        self.assertEqual({"hoonsor/APK-Photo"}, set(out))
        self.assertIn((PUBLIC_REPOS, "actions", False), fake.calls)
        self.assertIn((raw_url("APK-Photo"), None, False), fake.calls)
        self.assertTrue(any("::warning::" in x and "403" in x for x in logs))

    def test_expired_token_is_dropped(self):
        routes = {f"{API}/user": 401, PUBLIC_REPOS: [repo("APK-Photo")], raw_url("APK-Photo"): PHOTO}
        out, fake, logs = self.run_check(routes, {"GH_TOKEN": "old"})
        self.assertEqual({"hoonsor/APK-Photo"}, set(out))
        self.assertIn((PUBLIC_REPOS, None, False), fake.calls)
        self.assertTrue(any("過期" in x for x in logs))

    def test_other_account_token_falls_back(self):
        routes = {f"{API}/user": {"login": "someone"}, PUBLIC_REPOS: [], }
        _, fake, logs = self.run_check(routes, {"GH_TOKEN": "t"})
        self.assertNotIn(USER_REPOS, fake.urls())
        self.assertTrue(any("someone" in x for x in logs))

    def test_dedicated_token_must_work(self):
        # 設了專用 Secret 卻讀不到私有 repo：直接失敗，不默默退回公開
        for status in (401, 403):
            with self.subTest(status=status), self.assertRaises(SetupError) as ctx:
                self.run_check({f"{API}/user": status}, {"MANUAL_CHECK_TOKEN": "bad"})
            self.assertIn("MANUAL_CHECK_TOKEN", str(ctx.exception))
        with self.assertRaises(SetupError):
            self.run_check({f"{API}/user": {"login": "someone"}}, {"MANUAL_CHECK_TOKEN": "t"})

    def test_manifest_permission_error(self):
        routes = {
            f"{API}/user": {"login": OWNER},
            USER_REPOS: [repo("APK-GestureBox", private=True)],
            contents_url("APK-GestureBox"): 403,
        }
        with self.assertRaises(SetupError) as ctx:
            self.run_check(routes, {"GH_TOKEN": "t"})
        self.assertIn("APK-GestureBox", str(ctx.exception))
        self.assertIn("Contents: read", str(ctx.exception))

    def test_main_exit_code_on_setup_error(self):
        fake = FakeGitHub({f"{API}/user": 401})
        buf = io.StringIO()
        with mock.patch.object(mcc, "http_get", fake), mock.patch.dict(mcc.os.environ, {"MANUAL_CHECK_TOKEN": "bad"}), redirect_stdout(buf):
            self.assertEqual(2, mcc.main(["--github", OWNER]))
        self.assertIn("::error::", buf.getvalue())


class RealManualTest(unittest.TestCase):
    def test_real_manual_parses(self):
        apps, actions = parse_manual(MANUAL.read_text(encoding="utf-8"))
        self.assertIn("com.photobox.sorter", apps)
        self.assertIn((SELF, "dispatch_send"), actions)


if __name__ == "__main__":
    unittest.main()
