from concurrent.futures import ThreadPoolExecutor, as_completed
from datetime import datetime, timedelta, timezone

VN_TZ = timezone(timedelta(hours=7))
import json
import queue
import random
import re
import threading
import unicodedata
from urllib.parse import parse_qs, unquote, urlparse
import uuid

try:
    from curl_cffi import requests as cffi_requests
    HAS_CURL_CFFI = True
except ImportError:
    import requests as std_requests
    from requests.adapters import HTTPAdapter
    HAS_CURL_CFFI = False


CHECKCMT_ENDPOINT = "https://checkcmt.cc/"
TIKTOK_COMMENT_LIST_API = "https://www.tiktok.com/api/comment/list/"
TIKTOK_COMMENT_REPLY_API = "https://www.tiktok.com/api/comment/list/reply/"

TIKTOK_URL_RE = re.compile(
    r"^https?://(?:[a-z0-9-]+\.)?tiktok\.com/",
    re.IGNORECASE,
)
SHORT_TIKTOK_RE = re.compile(
    r"^https?://(?:(?:vm|vt|t|lite)\.tiktok\.com/|(?:www\.|m\.)?tiktok\.com/t/)",
    re.IGNORECASE,
)
EXTRACT_TIKTOK_URLS_RE = re.compile(
    r"(?:https?://)?(?:[a-z0-9-]+\.)?tiktok\.com/[^\s<>\"'\]\)]+",
    re.IGNORECASE,
)
VIDEO_PATH_RE = re.compile(
    r"/(?:@[^/?#]+/)?(?:video|photo|v)/(\d+)",
    re.IGNORECASE,
)
EMBED_VIDEO_PATH_RE = re.compile(
    r"/(?:embed/v2|i18n/share/video)/(\d+)",
    re.IGNORECASE,
)
SHORT_CODE_RE = re.compile(
    r"https?://(?:(?:vm|vt|t|lite)\.tiktok\.com|(?:www\.|m\.)?tiktok\.com/t)/([A-Za-z0-9_-]+)",
    re.IGNORECASE,
)
EMBEDDED_TIKTOK_URL_RE = re.compile(
    r"https?:\\?/\\?/(?:www\.|m\.)?tiktok\.com\\?/(?:@[^\"'\s<>]+\\?/)?(?:video|photo|v)\\?/\d+[^\"'\s<>]*",
    re.IGNORECASE,
)
CANONICAL_HREF_RE = re.compile(
    r'<link[^>]+rel=["\']canonical["\'][^>]+href=["\']([^"\']+)["\']',
    re.IGNORECASE,
)
OG_URL_RE = re.compile(
    r'<meta[^>]+property=["\']og:url["\'][^>]+content=["\']([^"\']+)["\']',
    re.IGNORECASE,
)
META_REFRESH_RE = re.compile(
    r'<meta[^>]+http-equiv=["\']refresh["\'][^>]+content=["\'][^"\']*url=([^"\';>\s]+)',
    re.IGNORECASE,
)
JS_ID_VID_RE = re.compile(r'"(?:aweme_id|itemId|item_id|videoId)"\s*:\s*"?(\d{15,22})"?')
JS_ID_CID_RE = re.compile(r'"(?:comment_id|share_comment_id|reply_comment_id|cid)"\s*:\s*"?(\d{15,22})"?')
UNIVERSAL_JSON_RE = re.compile(
    r'<script[^>]+id=["\'](?:__UNIVERSAL_DATA_FOR_REHYDRATION__|SIGI_STATE)["\'][^>]*>(.*?)</script>',
    re.IGNORECASE | re.DOTALL,
)
ZERO_WIDTH_RE = re.compile(r"[\u200b-\u200f\u202a-\u202e\u2060\ufeff]")

DESKTOP_UA = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
)
MOBILE_UA = (
    "Mozilla/5.0 (iPhone; CPU iPhone OS 17_6 like Mac OS X) AppleWebKit/605.1.15 "
    "(KHTML, like Gecko) Version/17.6 Mobile/15E148 Safari/604.1"
)
PREVIEW_BOT_UA = "WhatsApp/2.24.18.78 A"

SKIP_VIDEO_AUTHOR_KEYS = (
    "video_author",
    "aweme_author",
    "item_author",
    "video_info",
    "aweme_info",
    "video_owner",
)


class TikTokCommentCheckerEngine:
    """Backend engine extracted from TikTok Comment Checker ULTRA (GUI-free, SSE-ready)."""

    def __init__(self, event_queue: queue.Queue, stop_event: threading.Event, params: dict):
        self.event_queue = event_queue
        self.stop_event = stop_event
        self.params = params
        self.thread_local = threading.local()

        self.only_target_user = bool(params.get("only_target_user", True))
        self.manual_target_kw = str(params.get("kw_nick", "") or "").strip()

        self.meta_cache = {}
        self.meta_cache_lock = threading.Lock()
        self.target_user_lock = threading.Lock()
        self.target_user_profile = None

        self.direct_api_lock = threading.Lock()
        self.direct_api_blocks = 0
        self.direct_api_disabled = False

    # --- NORMALIZATION & HELPERS ---

    @staticmethod
    def clean_single_line(text):
        cleaned = ZERO_WIDTH_RE.sub("", str(text or ""))
        return re.sub(r"\s+", " ", cleaned).strip()

    @staticmethod
    def norm_identity(text):
        s = ZERO_WIDTH_RE.sub("", str(text or ""))
        s = unicodedata.normalize("NFKC", s)
        return re.sub(r"\s+", " ", s.strip()).lstrip("@").lower()

    @staticmethod
    def strip_accents(text):
        s = unicodedata.normalize("NFD", str(text or ""))
        return "".join(ch for ch in s if unicodedata.category(ch) != "Mn")

    @classmethod
    def matches_comment_keyword(cls, content, kw_cmt):
        kw = cls.clean_single_line(kw_cmt).lower()
        if not kw:
            return True
        txt = cls.clean_single_line(content).lower()
        if kw in txt:
            return True
        return cls.strip_accents(kw) in cls.strip_accents(txt)

    @classmethod
    def extract_safe_search_token(cls, display_name, handle=""):
        h = cls.clean_single_line(handle)
        if h and re.fullmatch(r"[A-Za-z0-9._-]{3,}", h):
            return h
        clean = cls.clean_single_line(display_name)
        if not clean:
            return ""
        parts = [
            p.strip(".,-_|/()[]")
            for p in clean.split()
            if len(p.strip(".,-_|/()[]")) >= 2
        ]
        pure_ascii_parts = [p for p in parts if re.fullmatch(r"[A-Za-z0-9._-]{3,}", p)]
        if pure_ascii_parts:
            return max(pure_ascii_parts, key=len)
        if parts:
            return max(parts, key=len)
        return clean

    @staticmethod
    def normalize_cookie_input(raw_text):
        s = (raw_text or "").strip()
        if not s:
            return ""
        if s.lower().startswith("curl "):
            unescaped = s.replace("^%^", "%").replace("^\\^\"", '"').replace("^", "")
            m = re.search(r'(?:-b|--cookie)\s+["\']([^"\']+(?:\\"[^"\']*)*)["\']', unescaped)
            if not m:
                m = re.search(r'-H\s+["\']cookie:\s*([^"\']+(?:\\"[^"\']*)*)["\']', unescaped, re.IGNORECASE)
            if m:
                return m.group(1).strip()
        return re.sub(r"^cookie:\s*", "", s, flags=re.IGNORECASE).strip()

    @staticmethod
    def extract_sessionid(raw_input):
        s = (raw_input or "").strip()
        if not s:
            return ""
        for key in ("sessionid", "sessionid_ss", "sid_tt"):
            m = re.search(rf"(?:^|;\s*){key}=([^;\s]+)", s)
            if m:
                return m.group(1).strip('"')
        if "=" not in s and ";" not in s and " " not in s:
            return s
        return ""

    @staticmethod
    def build_tiktok_cookie_header(raw_input):
        s = (raw_input or "").strip()
        if not s:
            return ""
        if "=" in s:
            return s
        return f"sessionid={s}; sessionid_ss={s}; sid_tt={s}"

    @staticmethod
    def format_proxy_dict(proxy_val):
        p = (proxy_val or "").strip()
        if not p:
            return None
        if "://" not in p:
            parts = p.split(":")
            if "@" in p:
                p = f"http://{p}"
            elif len(parts) == 4:
                host, port, user, pwd = parts
                p = f"http://{user}:{pwd}@{host}:{port}"
            else:
                p = f"http://{p}"
        return {"http": p, "https": p}

    @staticmethod
    def clean_extracted_url(url_str):
        u = ZERO_WIDTH_RE.sub("", str(url_str or "")).strip()
        u = u.rstrip(".,;:!?\"'”’)>]}…")
        if not u:
            return ""
        if not u.lower().startswith(("http://", "https://")):
            u = "https://" + u
        return u

    @staticmethod
    def canonical_dedupe_key(url_str):
        """Lowercase host, preserve path case so Base62 short codes remain distinct."""
        u = str(url_str or "").strip()
        if not u:
            return ""
        parsed = urlparse(u if "://" in u else f"https://{u}")
        host = (parsed.netloc or "").lower()
        path = (parsed.path or "").rstrip("/")
        query = f"?{parsed.query}" if parsed.query else ""
        if host:
            return f"{host}{path}{query}"
        return re.sub(r"^https?://", "", u, flags=re.IGNORECASE).rstrip("/")

    @classmethod
    def extract_links_from_text(cls, raw_text):
        raw = (raw_text or "").strip()
        if not raw:
            return []
        seen = set()
        unique_links = []
        for line in raw.splitlines():
            clean_line = ZERO_WIDTH_RE.sub("", line).strip()
            if not clean_line:
                continue
            matches = EXTRACT_TIKTOK_URLS_RE.findall(clean_line)
            if matches:
                for m_url in matches:
                    u = cls.clean_extracted_url(m_url)
                    if not u:
                        continue
                    key = cls.canonical_dedupe_key(u)
                    if key not in seen:
                        seen.add(key)
                        unique_links.append(u)
            else:
                key = cls.canonical_dedupe_key(clean_line)
                if key not in seen:
                    seen.add(key)
                    unique_links.append(clean_line)
        return unique_links

    @staticmethod
    def sanitize_display_name(raw_name):
        if raw_name is None or isinstance(raw_name, (dict, list, bool)):
            return ""
        name = ZERO_WIDTH_RE.sub("", str(raw_name))
        name = unicodedata.normalize("NFC", name).strip()
        if not name:
            return ""
        if name.startswith("@"):
            name = name[1:].strip()
        if name.isdigit():
            return ""
        return name

    # --- TARGET USER PROFILE ---

    @classmethod
    def _has_user_identity(cls, item):
        return bool(
            cls.norm_identity(item.get("user_name", ""))
            or cls.norm_identity(item.get("user_unique_id", ""))
            or str(item.get("user_uid") or "").strip()
        )

    @classmethod
    def _matches_target_profile(cls, identity, profile):
        if not profile:
            return True

        name_norm = cls.norm_identity(identity.get("user_name", ""))
        handle_norm = cls.norm_identity(identity.get("user_unique_id", ""))
        uid_str = str(identity.get("user_uid") or "").strip()

        if not (name_norm or handle_norm or uid_str):
            return False

        if profile.get("mode") == "manual":
            kw = profile.get("kw_norm", "")
            if not kw:
                return True
            if (kw in name_norm) or (kw in handle_norm):
                return True
            kw_no_acc = cls.strip_accents(kw)
            if kw_no_acc and (
                kw_no_acc in cls.strip_accents(name_norm)
                or kw_no_acc in cls.strip_accents(handle_norm)
            ):
                return True
            return False

        if uid_str and uid_str in profile.get("uids", ()):
            return True
        if handle_norm and (
            handle_norm in profile.get("unique_ids", ())
            or handle_norm in profile.get("names", ())
        ):
            return True
        if name_norm and (
            name_norm in profile.get("names", ())
            or name_norm in profile.get("unique_ids", ())
        ):
            return True
        return False

    def _compute_target_user_profile_from_records(self, records_list, is_final=False):
        if self.manual_target_kw:
            return {
                "mode": "manual",
                "kw_norm": self.norm_identity(self.manual_target_kw),
                "display": self.manual_target_kw,
                "api_kw": self.manual_target_kw,
                "api_token": self.extract_safe_search_token(self.manual_target_kw),
                "signature": ("manual", self.norm_identity(self.manual_target_kw)),
                "confident": True,
            }

        if not self.only_target_user:
            return None

        clusters = []
        uid_map = {}
        key_map = {}

        for r in records_list:
            if r.get("raw_status") == "DEAD" or not self._has_user_identity(r):
                continue

            uid_s = str(r.get("user_uid") or "").strip()
            h_raw = self.clean_single_line(r.get("user_unique_id", ""))
            n_raw = self.clean_single_line(r.get("user_name", ""))
            h_norm = self.norm_identity(h_raw)
            n_norm = self.norm_identity(n_raw)

            cl = None
            if uid_s and uid_s in uid_map:
                cl = uid_map[uid_s]
            elif h_norm and h_norm in key_map:
                cl = key_map[h_norm]
            elif n_norm and n_norm in key_map:
                cl = key_map[n_norm]

            if cl is None:
                cl = {
                    "uids": set(),
                    "unique_ids": set(),
                    "names": set(),
                    "display_counts": {},
                    "handle_counts": {},
                    "exact_hits": 0,
                    "total_hits": 0,
                }
                clusters.append(cl)

            raw_disp = n_raw or h_raw
            if uid_s:
                cl["uids"].add(uid_s)
                uid_map[uid_s] = cl
            if h_norm:
                cl["unique_ids"].add(h_norm)
                key_map[h_norm] = cl
            if n_norm:
                cl["names"].add(n_norm)
                key_map[n_norm] = cl
            if raw_disp:
                cl["display_counts"][raw_disp] = cl["display_counts"].get(raw_disp, 0) + 1
            if h_raw:
                cl["handle_counts"][h_raw] = cl["handle_counts"].get(h_raw, 0) + 1
            if r.get("cid_matched"):
                cl["exact_hits"] += 1
            cl["total_hits"] += 1

        if not clusters:
            return None

        best = max(
            clusters,
            key=lambda cl: (cl["exact_hits"] * 6 + cl["total_hits"], cl["exact_hits"], cl["total_hits"]),
        )
        display_name = (
            max(best["display_counts"].items(), key=lambda kv: kv[1])[0]
            if best["display_counts"]
            else next(iter(best["names"] or best["unique_ids"] or {"User"}))
        )
        best_handle = (
            max(best["handle_counts"].items(), key=lambda kv: kv[1])[0]
            if best["handle_counts"]
            else ""
        )

        confident = (best["exact_hits"] >= 1) or (best["total_hits"] >= 2) or is_final
        signature = (
            "auto",
            tuple(sorted(best["uids"])),
            tuple(sorted(best["unique_ids"])),
            tuple(sorted(best["names"])),
        )
        return {
            "mode": "auto",
            "uids": best["uids"],
            "unique_ids": best["unique_ids"],
            "names": best["names"],
            "display": display_name,
            "api_kw": display_name or best_handle,
            "api_handle": best_handle,
            "api_token": self.extract_safe_search_token(display_name, best_handle),
            "signature": signature,
            "confident": confident,
        }

    @staticmethod
    def _serialize_profile(profile):
        if not profile:
            return None
        return {
            "mode": profile.get("mode", "auto"),
            "display": profile.get("display", ""),
            "confident": bool(profile.get("confident", False)),
            "uids": sorted(profile.get("uids", ())),
            "unique_ids": sorted(profile.get("unique_ids", ())),
            "names": sorted(profile.get("names", ())),
            "kw_norm": profile.get("kw_norm", ""),
        }

    # --- TIME & URL PARSING ---

    @staticmethod
    def _normalize_timestamp(val):
        if val is None or isinstance(val, bool):
            return None
        if isinstance(val, (int, float)):
            ts = float(val)
        elif isinstance(val, str):
            s = val.strip()
            if not s:
                return None
            if re.fullmatch(r"\d+(?:\.\d+)?", s):
                ts = float(s)
            else:
                try:
                    dt = datetime.fromisoformat(s.replace("Z", "+00:00"))
                    ts = dt.timestamp()
                except Exception:
                    ts = None
                    for fmt in (
                        "%Y-%m-%d %H:%M:%S",
                        "%Y-%m-%d %H:%M",
                        "%d/%m/%Y %H:%M:%S",
                        "%d/%m/%Y %H:%M",
                        "%d-%m-%Y %H:%M:%S",
                        "%d-%m-%Y %H:%M",
                        "%Y/%m/%d %H:%M:%S",
                        "%Y/%m/%d %H:%M",
                    ):
                        try:
                            ts = datetime.strptime(s, fmt).timestamp()
                            break
                        except ValueError:
                            continue
                    if ts is None:
                        return None
        else:
            return None

        if ts > 1e11:
            ts /= 1000.0
        if ts < 1_451_606_400 or ts > 4_102_444_800:
            return None
        return ts

    @classmethod
    def _timestamp_from_snowflake(cls, id_str):
        if not id_str or not str(id_str).isdigit():
            return None
        try:
            raw_int = int(id_str)
            if raw_int <= (1 << 32):
                return None
            ts = raw_int >> 32
            return cls._normalize_timestamp(ts)
        except Exception:
            return None

    @staticmethod
    def _format_ts(ts):
        if ts is None:
            return "?"
        try:
            return datetime.fromtimestamp(ts, tz=VN_TZ).strftime("%d/%m %H:%M")
        except Exception:
            return "?"

    @staticmethod
    def _format_cmt_date_fields(cmt_ts):
        if cmt_ts is None:
            return {"cmt_ts": None, "cmt_date": "", "cmt_date_vn": "", "cmt_day": None}
        try:
            dt = datetime.fromtimestamp(cmt_ts, tz=VN_TZ)
            return {
                "cmt_ts": cmt_ts,
                "cmt_date": dt.strftime("%Y-%m-%d"),
                "cmt_date_vn": dt.strftime("%d/%m/%Y"),
                "cmt_day": dt.day,
            }
        except Exception:
            return {"cmt_ts": None, "cmt_date": "", "cmt_date_vn": "", "cmt_day": None}

    @staticmethod
    def _format_duration(diff_seconds):
        sec = max(0, int(round(diff_seconds)))
        if sec < 60:
            return f"{sec} giây"
        if sec < 3600:
            return f"{sec // 60} phút"
        if sec < 86400:
            h = sec // 3600
            m = (sec % 3600) // 60
            return f"{h}h {m:02d}p"
        days = sec // 86400
        rem_h = (sec % 86400) // 3600
        total_h = diff_seconds / 3600.0
        return f"{days} ngày {rem_h:02d}h ({total_h:.1f}h)"

    def _evaluate_time_rule(self, video_ts, cmt_ts, max_hours):
        if video_ts is None or cmt_ts is None:
            if cmt_ts is not None:
                return (
                    "VALID",
                    f"Sống (Cmt: {self._format_ts(cmt_ts)})",
                    f"Cmt: {self._format_ts(cmt_ts)}",
                    None,
                )
            return ("VALID", "Sống", "Cmt tồn tại", None)

        diff_sec = max(0.0, cmt_ts - video_ts)
        diff_hours = diff_sec / 3600.0
        max_sec = max_hours * 3600.0

        dur_str = self._format_duration(diff_sec)
        vid_str = self._format_ts(video_ts)
        cmt_str = self._format_ts(cmt_ts)
        time_summary = f"Sau {dur_str} | Video: {vid_str} → Cmt: {cmt_str}"

        if diff_sec <= max_sec:
            return ("VALID", f"Hợp lệ (≤{max_hours:g}h)", time_summary, diff_hours)
        return ("INVALID", f"Quá {max_hours:g}h ({dur_str})", time_summary, diff_hours)

    @staticmethod
    def _deep_unquote(text, max_rounds=3):
        cur = str(text or "")
        for _ in range(max_rounds):
            nxt = unquote(cur)
            if nxt == cur:
                break
            cur = nxt
        return cur

    @classmethod
    def _extract_nested_redirect_urls(cls, raw_url):
        out = []
        if not raw_url:
            return out
        parsed = urlparse(raw_url)
        qs = parse_qs(parsed.query)
        for nested_k in ("redirect_url", "u", "url", "target", "next"):
            for val in qs.get(nested_k) or []:
                decoded = cls._deep_unquote(val).strip()
                if decoded.startswith(("http://", "https://")) or "tiktok.com" in decoded.lower():
                    out.append(decoded)
        return out

    @staticmethod
    def _extract_short_code(raw_url):
        m = SHORT_CODE_RE.search(raw_url or "")
        return m.group(1) if m else ""

    @classmethod
    def _extract_comment_id_from_url(cls, raw_url):
        if not raw_url:
            return None
        candidates = [raw_url]
        deep_dec = cls._deep_unquote(raw_url)
        if deep_dec != raw_url:
            candidates.append(deep_dec)
        candidates.extend(cls._extract_nested_redirect_urls(raw_url))

        for url_text in candidates:
            parsed = urlparse(url_text)
            qs = parse_qs(parsed.query)
            for key in (
                "reply_comment_id",
                "share_reply_id",
                "reply_id",
                "comment_id",
                "share_comment_id",
                "top_comment_id",
                "cid",
                "commentId",
            ):
                vals = qs.get(key)
                if vals and vals[0].strip().isdigit() and vals[0].strip() != "0":
                    return vals[0].strip()
            if parsed.fragment:
                frag_qs = parse_qs(parsed.fragment)
                for key in ("reply_comment_id", "share_reply_id", "comment_id", "share_comment_id", "cid"):
                    vals = frag_qs.get(key)
                    if vals and vals[0].strip().isdigit() and vals[0].strip() != "0":
                        return vals[0].strip()
        return None

    @classmethod
    def _is_reply_url(cls, raw_url):
        if not raw_url:
            return False
        candidates = [raw_url]
        deep_dec = cls._deep_unquote(raw_url)
        if deep_dec != raw_url:
            candidates.append(deep_dec)
        candidates.extend(cls._extract_nested_redirect_urls(raw_url))

        for url_text in candidates:
            parsed = urlparse(url_text)
            qs = parse_qs(parsed.query)
            for key in ("reply_comment_id", "share_reply_id", "reply_id", "replyCommentId", "replyId"):
                vals = qs.get(key)
                if vals and vals[0].strip().isdigit() and vals[0].strip() != "0":
                    return True
            if parsed.fragment:
                frag_qs = parse_qs(parsed.fragment)
                for key in ("reply_comment_id", "share_reply_id", "reply_id"):
                    vals = frag_qs.get(key)
                    if vals and vals[0].strip().isdigit() and vals[0].strip() != "0":
                        return True
        return False

    @classmethod
    def _detect_is_reply(cls, obj, source_tag="", url_is_reply=False):
        if url_is_reply:
            return True
        if source_tag and "REP" in source_tag.upper():
            return True
        if not isinstance(obj, dict):
            return False
        if obj.get("_nested_reply"):
            return True

        own_cid = str(obj.get("cid") or obj.get("comment_id") or obj.get("id") or "").strip()

        for bool_k in ("is_reply", "isReply", "is_sub_comment", "isSubComment", "is_child"):
            val = obj.get(bool_k)
            if isinstance(val, bool) and val:
                return True
            if isinstance(val, (int, float)) and val == 1:
                return True
            if isinstance(val, str) and val.strip().lower() in ("true", "1", "yes"):
                return True

        for parent_k in (
            "reply_id",
            "replyId",
            "parent_id",
            "parentId",
            "parent_comment_id",
            "parentCommentId",
            "root_comment_id",
            "rootCommentId",
            "reply_to_reply_id",
            "replyToReplyId",
            "reply_comment_id",
            "replyCommentId",
            "to_comment_id",
        ):
            val = obj.get(parent_k)
            if val is None or isinstance(val, (dict, list, bool)):
                continue
            s_val = str(val).strip()
            if s_val and s_val not in ("0", "null", "None", "none", "false", "False"):
                if parent_k in ("reply_comment_id", "replyCommentId") or s_val != own_cid:
                    return True

        for target_k in (
            "reply_to_username",
            "reply_to_nickname",
            "reply_to_user_id",
            "reply_to_userid",
            "reply_to_user",
            "replyToUser",
            "reply_to",
            "at_user",
        ):
            val = obj.get(target_k)
            if isinstance(val, dict) and val:
                return True
            if isinstance(val, str) and val.strip() and val.strip() not in ("0", "null", "None"):
                return True
            if isinstance(val, (int, float)) and not isinstance(val, bool) and val > 0:
                return True

        for lvl_k in ("level", "comment_level", "depth"):
            val = obj.get(lvl_k)
            if isinstance(val, (int, float)) and not isinstance(val, bool):
                if (lvl_k == "depth" and val >= 1) or (lvl_k != "depth" and val >= 2):
                    return True

        c_type = str(obj.get("comment_type") or obj.get("type") or "").strip().lower()
        if c_type in ("reply", "sub_comment", "subcomment", "child", "reply_comment"):
            return True

        return False

    @classmethod
    def _parse_tiktok_url_parts(cls, raw_url):
        if not raw_url:
            return None, None, "", "video"

        candidates = [raw_url]
        deep_dec = cls._deep_unquote(raw_url)
        if deep_dec != raw_url:
            candidates.append(deep_dec)
        candidates.extend(cls._extract_nested_redirect_urls(raw_url))

        video_id = None
        media_type = "video"
        author = ""

        for cand in candidates:
            parsed = urlparse(cand)
            path = parsed.path or ""
            qs = parse_qs(parsed.query)

            if not video_id:
                m_vid = VIDEO_PATH_RE.search(path)
                if m_vid:
                    video_id = m_vid.group(1)
                    if "/photo/" in path.lower():
                        media_type = "photo"
                else:
                    m_embed = EMBED_VIDEO_PATH_RE.search(path)
                    if m_embed:
                        video_id = m_embed.group(1)

            if not video_id:
                for k in ("share_item_id", "item_id", "aweme_id", "video_id"):
                    vals = qs.get(k)
                    if vals and vals[0].strip().isdigit():
                        video_id = vals[0].strip()
                        break

            if not author:
                m_auth = re.search(r"/@([^/?#&]+)", cand)
                if m_auth:
                    author = m_auth.group(1)

        comment_id = cls._extract_comment_id_from_url(raw_url)
        return video_id, comment_id, author, media_type

    @staticmethod
    def _normalize_url_key(url_str):
        s = (url_str or "").strip()
        if not s:
            return ""
        s = re.sub(r"^https?://", "", s, flags=re.IGNORECASE)
        s = re.sub(r"^(?:www\.|m\.)", "", s, flags=re.IGNORECASE)
        return s.rstrip("/")

    # --- HTTP SESSION ---

    def _get_http_session(self):
        sess = getattr(self.thread_local, "sess", None)
        if sess is None:
            if HAS_CURL_CFFI:
                sess = cffi_requests.Session(impersonate="chrome")
            else:
                sess = std_requests.Session()
                adapter = HTTPAdapter(pool_connections=32, pool_maxsize=32)
                sess.mount("http://", adapter)
                sess.mount("https://", adapter)
            self.thread_local.sess = sess
            self.thread_local.tiktok_warmed = False
        return sess

    def _warm_up_tiktok_session(self, proxy_dict=None):
        sess = self._get_http_session()
        if getattr(self.thread_local, "tiktok_warmed", False):
            return
        self.thread_local.tiktok_warmed = True
        resp = None
        try:
            req_kwargs = {"proxies": proxy_dict} if proxy_dict else {}
            resp = sess.get(
                "https://www.tiktok.com/explore",
                headers={
                    "User-Agent": DESKTOP_UA,
                    "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                    "Accept-Language": "vi-VN,vi;q=0.9,en-US;q=0.8",
                },
                timeout=6,
                **req_kwargs,
            )
        except Exception:
            pass
        finally:
            if resp is not None:
                try:
                    resp.close()
                except Exception:
                    pass

    def _emit_raw(self, line: str):
        self.event_queue.put(("raw", {"line": line[:600]}))

    # --- TIER 1: RESOLVE SHORT URLS & SSR ---

    @classmethod
    def _extract_ssr_comment_info(cls, html_text, comment_id, url_is_reply=False):
        if not html_text or not comment_id:
            return "", "", "", "", None, url_is_reply
        for m in UNIVERSAL_JSON_RE.finditer(html_text):
            raw = m.group(1).strip()
            if not raw:
                continue
            try:
                blob = json.loads(raw)
            except Exception:
                continue

            found_nick = ""
            found_unique_id = ""
            found_uid = ""
            found_text = ""
            found_ts = None
            found_is_reply = url_is_reply

            def walk(node):
                nonlocal found_nick, found_unique_id, found_uid, found_text, found_ts, found_is_reply
                if found_nick or found_unique_id:
                    return
                if isinstance(node, dict):
                    cid_val = str(node.get("cid") or node.get("id") or "")
                    if cid_val == str(comment_id) and ("text" in node or "user" in node):
                        user_obj = node.get("user") if isinstance(node.get("user"), dict) else {}
                        nick = cls.sanitize_display_name(
                            user_obj.get("nickname") or node.get("nickname")
                        )
                        u_handle = cls.sanitize_display_name(
                            user_obj.get("unique_id")
                            or user_obj.get("uniqueId")
                            or node.get("unique_id")
                        )
                        u_uid = str(
                            user_obj.get("uid")
                            or user_obj.get("id")
                            or user_obj.get("sec_uid")
                            or ""
                        ).strip()
                        found_nick = nick or u_handle
                        found_unique_id = u_handle
                        found_uid = u_uid
                        found_text = str(node.get("text") or "").strip()
                        found_ts = cls._normalize_timestamp(
                            node.get("create_time") or node.get("createTime")
                        )
                        found_is_reply = cls._detect_is_reply(node, url_is_reply=url_is_reply)
                        return
                    for v in node.values():
                        walk(v)
                elif isinstance(node, list):
                    for item in node:
                        walk(item)

            walk(blob)
            if found_nick or found_unique_id or found_text:
                return found_nick, found_unique_id, found_uid, found_text, found_ts, found_is_reply
        return "", "", "", "", None, url_is_reply

    def _resolve_single_link_metadata(self, orig_url, proxy_dict=None):
        with self.meta_cache_lock:
            cached = self.meta_cache.get(orig_url)
            if cached and cached.get("video_id"):
                return dict(cached)

        sess = self._get_http_session()
        current = orig_url.strip()
        if not current.startswith(("http://", "https://")):
            current = "https://" + current

        short_code = self._extract_short_code(current)
        preserved_vid, preserved_cid, preserved_owner, preserved_media = self._parse_tiktok_url_parts(current)
        url_is_reply = self._is_reply_url(current)
        resolved_url = current
        ssr_nick = ""
        ssr_unique_id = ""
        ssr_uid = ""
        ssr_text = ""
        ssr_cmt_ts = None
        ssr_is_reply = url_is_reply

        req_kwargs = {"proxies": proxy_dict} if proxy_dict else {}

        def harvest_url(url_candidate):
            nonlocal preserved_vid, preserved_cid, preserved_owner, preserved_media, resolved_url, url_is_reply
            if not url_candidate:
                return
            if self._is_reply_url(url_candidate):
                url_is_reply = True
            v_h, c_h, o_h, m_h = self._parse_tiktok_url_parts(url_candidate)
            if v_h:
                preserved_vid = v_h
                preserved_media = m_h or preserved_media
                resolved_url = url_candidate
            if c_h:
                preserved_cid = c_h
            if o_h:
                preserved_owner = o_h

        def harvest_html(html_txt):
            nonlocal preserved_vid, preserved_cid, ssr_nick, ssr_unique_id, ssr_uid, ssr_text, ssr_cmt_ts, ssr_is_reply
            if not html_txt:
                return
            if not preserved_vid:
                for regex_obj in (CANONICAL_HREF_RE, OG_URL_RE, META_REFRESH_RE, EMBEDDED_TIKTOK_URL_RE):
                    m_u = regex_obj.search(html_txt)
                    if m_u:
                        cand = (
                            m_u.group(1) if regex_obj is not EMBEDDED_TIKTOK_URL_RE else m_u.group(0)
                        ).replace("\\/", "/")
                        harvest_url(cand)
                        if preserved_vid:
                            break
            if not preserved_vid:
                m_js_v = JS_ID_VID_RE.search(html_txt)
                if m_js_v:
                    preserved_vid = m_js_v.group(1)
            if not preserved_cid:
                m_js_c = JS_ID_CID_RE.search(html_txt)
                if m_js_c:
                    preserved_cid = m_js_c.group(1)
            if preserved_cid and not (ssr_nick or ssr_unique_id):
                (
                    ssr_nick,
                    ssr_unique_id,
                    ssr_uid,
                    ssr_text,
                    ssr_cmt_ts,
                    ssr_is_reply,
                ) = self._extract_ssr_comment_info(html_txt, preserved_cid, url_is_reply=url_is_reply)

        if SHORT_TIKTOK_RE.match(current) or not preserved_vid:
            strategies = [
                ("HEAD", MOBILE_UA, False),
                ("GET", MOBILE_UA, False),
                ("GET", PREVIEW_BOT_UA, False),
                ("GET", DESKTOP_UA, True),
            ]
            for method, ua, auto_redir in strategies:
                if self.stop_event.is_set() or (preserved_vid and preserved_cid):
                    break
                headers = {
                    "User-Agent": ua,
                    "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                    "Accept-Language": "vi-VN,vi;q=0.9,en-US;q=0.8,en;q=0.7",
                }
                if auto_redir:
                    resp = None
                    try:
                        resp = sess.get(
                            current, headers=headers, timeout=9, allow_redirects=True, **req_kwargs
                        )
                        for h_resp in getattr(resp, "history", []) or []:
                            harvest_url(h_resp.headers.get("Location") or h_resp.headers.get("location") or "")
                            harvest_url(str(getattr(h_resp, "url", "") or ""))
                        harvest_url(str(getattr(resp, "url", "") or ""))
                        if resp.status_code == 200:
                            harvest_html(resp.text or "")
                    except Exception:
                        pass
                    finally:
                        if resp is not None:
                            try:
                                resp.close()
                            except Exception:
                                pass
                else:
                    hop_url = current
                    for _ in range(10):
                        if self.stop_event.is_set():
                            break
                        resp = None
                        try:
                            if method == "HEAD":
                                resp = sess.head(
                                    hop_url, headers=headers, timeout=7, allow_redirects=False, **req_kwargs
                                )
                            else:
                                resp = sess.get(
                                    hop_url, headers=headers, timeout=9, allow_redirects=False, **req_kwargs
                                )
                            code = resp.status_code
                            if code in (301, 302, 303, 307, 308):
                                loc = resp.headers.get("Location") or resp.headers.get("location") or ""
                                if not loc:
                                    break
                                if loc.startswith("/"):
                                    loc = f"https://www.tiktok.com{loc}"
                                harvest_url(loc)
                                if "/login" in loc.lower():
                                    nested = self._extract_nested_redirect_urls(loc)
                                    if nested:
                                        harvest_url(nested[0])
                                        hop_url = nested[0]
                                        if preserved_vid:
                                            break
                                        continue
                                hop_url = loc
                                if preserved_vid and (
                                    preserved_cid or "/video/" in loc.lower() or "/photo/" in loc.lower()
                                ):
                                    break
                                continue
                            if code == 200 and method == "GET":
                                harvest_url(str(getattr(resp, "url", "") or hop_url))
                                harvest_html(resp.text or "")
                            break
                        except Exception:
                            break
                        finally:
                            if resp is not None:
                                try:
                                    resp.close()
                                except Exception:
                                    pass

                if preserved_vid:
                    break
                if self.stop_event.wait(random.uniform(0.06, 0.16)):
                    break

        vid_id, cmt_id, video_owner, media_type = self._parse_tiktok_url_parts(resolved_url)
        vid_id = vid_id or preserved_vid
        cmt_id = cmt_id or preserved_cid
        video_owner = video_owner or preserved_owner
        media_type = media_type or preserved_media or "video"

        if vid_id:
            owner_slug = f"@{video_owner}" if video_owner else "@_"
            canonical_url = f"https://www.tiktok.com/{owner_slug}/{media_type}/{vid_id}"
            if cmt_id:
                canonical_url += f"?comment_id={cmt_id}"
        else:
            canonical_url = resolved_url

        meta = {
            "orig_url": orig_url,
            "short_code": short_code,
            "resolved_url": resolved_url,
            "canonical_url": canonical_url,
            "video_id": vid_id or "",
            "comment_id": cmt_id or "",
            "url_is_reply": bool(url_is_reply or ssr_is_reply),
            "video_owner": video_owner or "",
            "video_ts": self._timestamp_from_snowflake(vid_id),
            "cmt_ts": ssr_cmt_ts or self._timestamp_from_snowflake(cmt_id),
            "ssr_nick": ssr_nick,
            "ssr_unique_id": ssr_unique_id,
            "ssr_uid": ssr_uid,
            "ssr_text": ssr_text,
            "ssr_is_reply": bool(ssr_is_reply or url_is_reply),
        }
        if vid_id:
            with self.meta_cache_lock:
                self.meta_cache[orig_url] = dict(meta)
        return meta

    # --- TIER 2: DIRECT TIKTOK API ---

    @staticmethod
    def _deep_find_first(obj, candidate_keys, skip_parent_keys=()):
        if isinstance(obj, dict):
            for k in candidate_keys:
                if k in obj and obj[k] not in (None, "", [], {}):
                    return obj[k]
            for k, v in obj.items():
                if k in skip_parent_keys:
                    continue
                if isinstance(v, (dict, list)):
                    found = TikTokCommentCheckerEngine._deep_find_first(
                        v, candidate_keys, skip_parent_keys
                    )
                    if found not in (None, "", [], {}):
                        return found
        elif isinstance(obj, list):
            for item in obj:
                if isinstance(item, (dict, list)):
                    found = TikTokCommentCheckerEngine._deep_find_first(
                        item, candidate_keys, skip_parent_keys
                    )
                    if found not in (None, "", [], {}):
                        return found
        return None

    @classmethod
    def _extract_commenter_identity(cls, comment_obj):
        if not isinstance(comment_obj, dict):
            return "", "", ""

        user_dict = comment_obj.get("user") if isinstance(comment_obj.get("user"), dict) else None
        search_target = user_dict if user_dict else comment_obj

        raw_nick = cls._deep_find_first(
            search_target,
            (
                "nickname",
                "nick_name",
                "display_name",
                "commenter_name",
                "user_nickname",
                "author_nickname",
                "author_name",
            ),
            skip_parent_keys=SKIP_VIDEO_AUTHOR_KEYS,
        )
        if not raw_nick and user_dict is not None:
            raw_nick = cls._deep_find_first(
                comment_obj,
                ("nickname", "nick_name", "display_name", "commenter_name", "user_nickname"),
                skip_parent_keys=SKIP_VIDEO_AUTHOR_KEYS,
            )

        raw_handle = cls._deep_find_first(
            search_target,
            ("unique_id", "uniqueId", "username", "user_handle", "screen_name"),
            skip_parent_keys=SKIP_VIDEO_AUTHOR_KEYS,
        )
        if not raw_handle and user_dict is not None:
            raw_handle = cls._deep_find_first(
                comment_obj,
                ("unique_id", "uniqueId", "username", "user_handle"),
                skip_parent_keys=SKIP_VIDEO_AUTHOR_KEYS,
            )

        raw_uid = cls._deep_find_first(
            search_target,
            ("uid", "user_id", "sec_uid", "id") if user_dict else ("uid", "user_id", "sec_uid"),
            skip_parent_keys=SKIP_VIDEO_AUTHOR_KEYS,
        )

        clean_nick = cls.sanitize_display_name(raw_nick)
        clean_handle = cls.sanitize_display_name(raw_handle)
        if not clean_nick:
            raw_fallback = cls._deep_find_first(
                search_target,
                ("user_name", "screen_name", "author"),
                skip_parent_keys=SKIP_VIDEO_AUTHOR_KEYS,
            )
            clean_nick = cls.sanitize_display_name(raw_fallback) or clean_handle

        clean_uid = str(raw_uid or "").strip() if not isinstance(raw_uid, (dict, list, bool)) else ""
        return clean_nick, clean_handle, clean_uid

    def _build_direct_record(
        self, orig_idx, orig_url, meta, found_obj, cid_matched, max_hours, source_tag
    ):
        nick, handle, uid = self._extract_commenter_identity(found_obj)
        cmt_text = str(found_obj.get("text") or "").strip()
        obj_cid = str(found_obj.get("cid") or "") or meta.get("comment_id", "")
        vid_id = meta.get("video_id", "")
        is_reply = self._detect_is_reply(
            found_obj,
            source_tag=source_tag,
            url_is_reply=meta.get("url_is_reply", False),
        )
        cmt_ts = (
            self._normalize_timestamp(found_obj.get("create_time"))
            or meta.get("cmt_ts")
            or self._timestamp_from_snowflake(obj_cid)
        )
        video_ts = meta.get("video_ts") or self._timestamp_from_snowflake(vid_id)
        status, reason, time_summary, diff_hours = self._evaluate_time_rule(
            video_ts, cmt_ts, max_hours
        )
        self._emit_raw(
            f"[{source_tag}] vid={vid_id} cid={obj_cid} reply={is_reply} exact={cid_matched} user={nick or handle}"
        )
        return {
            "idx": orig_idx,
            "url": orig_url,
            "canonical_url": meta.get("canonical_url") or orig_url,
            "user_name": nick or handle,
            "user_unique_id": handle,
            "user_uid": uid,
            "cid_matched": cid_matched,
            "is_reply": is_reply,
            "content": cmt_text,
            "raw_status": status,
            "status": status,
            "reason": reason,
            "time_summary": time_summary,
            "diff_hours": diff_hours,
            **self._format_cmt_date_fields(cmt_ts),
            "source": source_tag,
        }

    def _fetch_comment_direct_tiktok(
        self,
        orig_idx,
        orig_url,
        meta,
        raw_cookie,
        proxy_dict,
        max_hours,
        locked_profile=None,
        kw_cmt="",
    ):
        vid_id = meta.get("video_id", "")
        cmt_id = meta.get("comment_id", "")
        if not vid_id:
            return None

        if cmt_id and (meta.get("ssr_nick") or meta.get("ssr_unique_id")):
            if not self.matches_comment_keyword(meta.get("ssr_text", ""), kw_cmt):
                return None
            status, reason, time_summary, diff_hours = self._evaluate_time_rule(
                meta.get("video_ts"), meta.get("cmt_ts"), max_hours
            )
            return {
                "idx": orig_idx,
                "url": orig_url,
                "canonical_url": meta.get("canonical_url") or orig_url,
                "user_name": meta.get("ssr_nick") or meta.get("ssr_unique_id", ""),
                "user_unique_id": meta.get("ssr_unique_id", ""),
                "user_uid": meta.get("ssr_uid", ""),
                "cid_matched": True,
                "is_reply": bool(meta.get("ssr_is_reply") or meta.get("url_is_reply")),
                "content": meta.get("ssr_text", ""),
                "raw_status": status,
                "status": status,
                "reason": reason,
                "time_summary": time_summary,
                "diff_hours": diff_hours,
                **self._format_cmt_date_fields(meta.get("cmt_ts")),
                "source": "SSR",
            }

        if not cmt_id and not (locked_profile and locked_profile.get("confident")):
            return None

        with self.direct_api_lock:
            if self.direct_api_disabled:
                return None

        sess = self._get_http_session()
        if not raw_cookie:
            self._warm_up_tiktok_session(proxy_dict=proxy_dict)

        headers = {
            "User-Agent": DESKTOP_UA,
            "Accept": "application/json, text/plain, */*",
            "Accept-Language": "vi-VN,vi;q=0.9,en-US;q=0.8",
            "Referer": meta.get("canonical_url") or f"https://www.tiktok.com/@_/video/{vid_id}",
        }
        cookie_hdr = self.build_tiktok_cookie_header(raw_cookie)
        if cookie_hdr:
            headers["Cookie"] = cookie_hdr

        req_kwargs = {"proxies": proxy_dict} if proxy_dict else {}

        params = {
            "aid": "1988",
            "aweme_id": vid_id,
            "count": "50",
            "cursor": "0",
            "current_region": "VN",
            "app_language": "vi-VN",
        }
        if cmt_id:
            params["insert_ids"] = cmt_id

        resp = None
        try:
            resp = sess.get(
                TIKTOK_COMMENT_LIST_API,
                params=params,
                headers=headers,
                timeout=9,
                **req_kwargs,
            )
            if resp.status_code in (403, 429) or not resp.text:
                with self.direct_api_lock:
                    self.direct_api_blocks += 1
                    if self.direct_api_blocks >= 12:
                        self.direct_api_disabled = True
                return None
            if resp.status_code != 200:
                return None

            data = resp.json()
            comments = data.get("comments")
            if not isinstance(comments, list) or not comments:
                if data.get("status_code") not in (0, None):
                    with self.direct_api_lock:
                        self.direct_api_blocks += 1
                        if self.direct_api_blocks >= 12:
                            self.direct_api_disabled = True
                return None

            with self.direct_api_lock:
                self.direct_api_blocks = 0

            if cmt_id:
                for c_obj in comments:
                    if not isinstance(c_obj, dict):
                        continue
                    if str(c_obj.get("cid") or "") == cmt_id:
                        if not self.matches_comment_keyword(c_obj.get("text", ""), kw_cmt):
                            return None
                        return self._build_direct_record(
                            orig_idx, orig_url, meta, c_obj, True, max_hours, "DIRECT"
                        )
                    replies = c_obj.get("reply_comment")
                    if isinstance(replies, list):
                        for rep in replies:
                            if isinstance(rep, dict) and str(rep.get("cid") or "") == cmt_id:
                                if not self.matches_comment_keyword(rep.get("text", ""), kw_cmt):
                                    return None
                                return self._build_direct_record(
                                    orig_idx, orig_url, meta, rep, True, max_hours, "DIRECT-REP"
                                )

                checked_parents = 0
                for cand_parent in comments[:5]:
                    if self.stop_event.is_set() or checked_parents >= 3:
                        break
                    if not isinstance(cand_parent, dict):
                        continue
                    parent_cid = str(cand_parent.get("cid") or "")
                    reply_total = int(cand_parent.get("reply_comment_total") or 0)
                    loaded_reps = cand_parent.get("reply_comment") or []
                    if not parent_cid or reply_total <= len(loaded_reps):
                        continue
                    checked_parents += 1
                    r_rep = None
                    try:
                        r_rep = sess.get(
                            TIKTOK_COMMENT_REPLY_API,
                            params={
                                "aid": "1988",
                                "item_id": vid_id,
                                "comment_id": parent_cid,
                                "count": "50",
                                "cursor": "0",
                                "current_region": "VN",
                            },
                            headers=headers,
                            timeout=8,
                            **req_kwargs,
                        )
                        if r_rep.status_code == 200 and r_rep.text:
                            rep_list = r_rep.json().get("comments") or []
                            for rep in rep_list:
                                if isinstance(rep, dict) and str(rep.get("cid") or "") == cmt_id:
                                    if not self.matches_comment_keyword(rep.get("text", ""), kw_cmt):
                                        return None
                                    return self._build_direct_record(
                                        orig_idx, orig_url, meta, rep, True, max_hours, "DIRECT-REP2"
                                    )
                    except Exception:
                        pass
                    finally:
                        if r_rep is not None:
                            try:
                                r_rep.close()
                            except Exception:
                                pass

            if locked_profile and locked_profile.get("confident") and (
                self.only_target_user or self.manual_target_kw
            ):
                for c_obj in comments:
                    if not isinstance(c_obj, dict):
                        continue
                    n, h, u = self._extract_commenter_identity(c_obj)
                    if self._matches_target_profile(
                        {"user_name": n, "user_unique_id": h, "user_uid": u},
                        locked_profile,
                    ) and self.matches_comment_keyword(c_obj.get("text", ""), kw_cmt):
                        return self._build_direct_record(
                            orig_idx, orig_url, meta, c_obj, False, max_hours, "DIRECT-USR"
                        )
                    for rep in c_obj.get("reply_comment") or []:
                        if not isinstance(rep, dict):
                            continue
                        rn, rh, ru = self._extract_commenter_identity(rep)
                        if self._matches_target_profile(
                            {"user_name": rn, "user_unique_id": rh, "user_uid": ru},
                            locked_profile,
                        ) and self.matches_comment_keyword(rep.get("text", ""), kw_cmt):
                            return self._build_direct_record(
                                orig_idx, orig_url, meta, rep, False, max_hours, "DIRECT-USR-REP"
                            )
            return None
        except Exception:
            return None
        finally:
            if resp is not None:
                try:
                    resp.close()
                except Exception:
                    pass

    # --- TIER 3 & 4: checkcmt.cc STREAMING API ---

    @staticmethod
    def _build_multipart_payload(fields_list):
        boundary = f"----WebKitFormBoundary{uuid.uuid4().hex[:16]}"
        chunks = []
        for name, value in fields_list:
            chunks.append(
                f"--{boundary}\r\n"
                f'Content-Disposition: form-data; name="{name}"\r\n\r\n'
                f"{value}\r\n"
            )
        chunks.append(f"--{boundary}--\r\n")
        return "".join(chunks).encode("utf-8"), f"multipart/form-data; boundary={boundary}"

    @classmethod
    def _extract_obj_comment_id(cls, obj):
        if not isinstance(obj, dict):
            return ""
        for k in ("comment_id", "cid", "reply_comment_id", "share_comment_id"):
            val = obj.get(k)
            if val is not None and str(val).strip().isdigit():
                return str(val).strip()
        if "text" in obj or "comment" in obj or "user" in obj:
            raw_id = obj.get("id")
            if raw_id is not None and str(raw_id).strip().isdigit():
                return str(raw_id).strip()
        return ""

    def _find_batch_position_smart(
        self,
        batch_items,
        meta_map,
        finalized_positions,
        unresolved_vid_binding,
        raw_link,
        resolved_from_api,
        api_vid_id,
        api_cmt_id,
        payload,
    ):
        if api_cmt_id:
            for pos, (orig_idx, _) in enumerate(batch_items):
                exp_cid = meta_map.get(orig_idx, {}).get("comment_id", "")
                if exp_cid and exp_cid == api_cmt_id:
                    return pos, True

        cand_urls = [u for u in (raw_link, resolved_from_api) if u]
        cand_norm_urls = {self._normalize_url_key(u) for u in cand_urls}
        cand_short_codes = {self._extract_short_code(u) for u in cand_urls} - {""}

        if cand_norm_urls or cand_short_codes:
            for prefer_open in (True, False):
                for pos, (orig_idx, orig_u) in enumerate(batch_items):
                    if prefer_open and pos in finalized_positions:
                        continue
                    m_info = meta_map.get(orig_idx, {})
                    if cand_short_codes and m_info.get("short_code") in cand_short_codes:
                        return pos, False
                    known_keys = {
                        self._normalize_url_key(orig_u),
                        self._normalize_url_key(m_info.get("resolved_url", "")),
                        self._normalize_url_key(m_info.get("canonical_url", "")),
                    } - {""}
                    if cand_norm_urls & known_keys:
                        return pos, False

        if api_vid_id:
            if api_vid_id in unresolved_vid_binding:
                return unresolved_vid_binding[api_vid_id], False
            for prefer_open in (True, False):
                for pos, (orig_idx, _) in enumerate(batch_items):
                    if prefer_open and pos in finalized_positions:
                        continue
                    if meta_map.get(orig_idx, {}).get("video_id") == api_vid_id:
                        return pos, False

        for idx_k in ("link_index", "index", "idx"):
            raw_i = payload.get(idx_k)
            if isinstance(raw_i, int):
                if 0 <= raw_i < len(batch_items):
                    return raw_i, False
                if 1 <= raw_i <= len(batch_items) and idx_k == "link_index":
                    return raw_i - 1, False

        if len(batch_items) == 1:
            return 0, False

        if api_vid_id:
            bound_positions = set(unresolved_vid_binding.values())
            for pos, (orig_idx, _) in enumerate(batch_items):
                if pos in finalized_positions or pos in bound_positions:
                    continue
                if not meta_map.get(orig_idx, {}).get("video_id"):
                    unresolved_vid_binding[api_vid_id] = pos
                    return pos, False

        return None, False

    def _extract_comment_candidates_from_payload(self, payload):
        comments_arr = self._deep_find_first(payload, ("comments", "comment_list", "items"))
        if isinstance(comments_arr, list):
            out = []
            for c in comments_arr:
                if not isinstance(c, dict):
                    continue
                out.append(c)
                nested_reps = c.get("reply_comment") or c.get("replies")
                if isinstance(nested_reps, list):
                    for rep in nested_reps:
                        if isinstance(rep, dict):
                            rep_copy = dict(rep)
                            rep_copy["_nested_reply"] = True
                            out.append(rep_copy)
            return out, True
        return [payload], False

    @staticmethod
    def _unpack_json_records(obj):
        if isinstance(obj, list):
            return [x for x in obj if isinstance(x, dict)]
        if isinstance(obj, dict):
            for wrap_k in ("results", "records", "data"):
                val = obj.get(wrap_k)
                if isinstance(val, list) and val and all(isinstance(x, dict) for x in val):
                    return val
            return [obj]
        return []

    def _query_checkcmt_batch(
        self,
        batch_items,
        meta_map,
        sessionid_val,
        proxy_val,
        kw_nick,
        kw_cmt,
        fetch_mode,
        comments_per_link,
        use_orig_url,
        max_hours,
        locked_profile,
        on_finalized_cb=None,
    ):
        if self.stop_event.is_set() or not batch_items:
            return {}

        links_for_api = []
        for orig_idx, orig_u in batch_items:
            if use_orig_url:
                links_for_api.append(orig_u)
            else:
                pc_u = meta_map.get(orig_idx, {}).get("canonical_url") or orig_u
                links_for_api.append(pc_u)

        links_block = "\r\n".join(links_for_api)
        target_match = str(max(1000, len(batch_items) * max(comments_per_link, 50)))

        fields = [
            ("action", "stream"),
            ("sessionid", sessionid_val),
            ("proxy", proxy_val),
            ("fetch_mode", fetch_mode),
            ("target_match", target_match),
            ("comments_per_link", str(comments_per_link)),
            ("date_from", ""),
            ("date_to", ""),
            ("kw_nickname", kw_nick),
            ("kw_comment", kw_cmt),
            ("filter_mode", "OR"),
            ("links", links_block),
        ]

        body_bytes, content_type = self._build_multipart_payload(fields)
        headers = {
            "accept": "*/*",
            "accept-language": "vi,en-GB;q=0.9,en-US;q=0.8,en;q=0.7",
            "cache-control": "no-cache",
            "content-type": content_type,
            "origin": "https://checkcmt.cc",
            "pragma": "no-cache",
            "referer": "https://checkcmt.cc/",
            "user-agent": DESKTOP_UA,
        }

        sess = self._get_http_session()
        best_by_pos = {}
        finalized_positions = set()
        unresolved_vid_binding = {}

        def process_payload(payload):
            if not isinstance(payload, dict):
                return
            ev_type = str(
                payload.get("type") or payload.get("event") or payload.get("action") or ""
            ).strip().lower()
            if ev_type in (
                "ping",
                "heartbeat",
                "progress",
                "start",
                "init",
                "done",
                "complete",
                "finished",
                "summary",
            ):
                return

            raw_link = str(
                self._deep_find_first(
                    payload,
                    ("input_url", "original_url", "short_url", "url", "link", "target_url", "share_url"),
                )
                or ""
            ).strip()
            resolved_from_api = str(
                self._deep_find_first(
                    payload,
                    ("resolved_url", "final_url", "full_url", "pc_url", "redirect_url"),
                )
                or ""
            ).strip()
            api_vid_id = str(
                self._deep_find_first(payload, ("video_id", "aweme_id", "item_id", "vid")) or ""
            ).strip()
            top_cmt_id = str(
                self._deep_find_first(payload, ("comment_id", "cid", "reply_comment_id")) or ""
            ).strip()

            payload_url_reply = False
            for cand_u in (raw_link, resolved_from_api):
                if cand_u:
                    if self._is_reply_url(cand_u):
                        payload_url_reply = True
                    p_v, p_c, _, _ = self._parse_tiktok_url_parts(cand_u)
                    if not api_vid_id and p_v:
                        api_vid_id = p_v
                    if not top_cmt_id and p_c:
                        top_cmt_id = p_c

            pos, top_cid_matched = self._find_batch_position_smart(
                batch_items,
                meta_map,
                finalized_positions,
                unresolved_vid_binding,
                raw_link,
                resolved_from_api,
                api_vid_id,
                top_cmt_id,
                payload,
            )
            if pos is None:
                return

            orig_idx, orig_url = batch_items[pos]
            with self.meta_cache_lock:
                meta = meta_map.get(orig_idx, {})
                if payload_url_reply and not meta.get("url_is_reply"):
                    meta["url_is_reply"] = True
                if api_vid_id and not meta.get("video_id"):
                    meta["video_id"] = api_vid_id
                    meta["video_ts"] = meta.get("video_ts") or self._timestamp_from_snowflake(api_vid_id)
                    if resolved_from_api and not SHORT_TIKTOK_RE.match(resolved_from_api):
                        meta["canonical_url"] = resolved_from_api
                    elif raw_link and not SHORT_TIKTOK_RE.match(raw_link):
                        meta["canonical_url"] = raw_link
                    self.meta_cache[orig_url] = dict(meta)
                meta_snap = dict(meta)

            expected_cid = meta_snap.get("comment_id", "")

            cand_objs, was_list = self._extract_comment_candidates_from_payload(payload)
            if not cand_objs:
                return

            video_ts_top = None
            for vk in ("video_time", "video_create_time", "aweme_time", "post_time", "video_date"):
                raw_v = self._deep_find_first(payload, (vk,))
                video_ts_top = self._normalize_timestamp(raw_v)
                if video_ts_top is not None:
                    break

            for c_obj in cand_objs:
                obj_cid = self._extract_obj_comment_id(c_obj) or ("" if was_list else top_cmt_id)
                cmt_text_val = self._deep_find_first(
                    c_obj,
                    ("comment", "text", "content", "cmt", "comment_text", "comment_content", "body"),
                )
                cmt_text = (
                    str(cmt_text_val or "").strip()
                    if not isinstance(cmt_text_val, (dict, list))
                    else ""
                )
                nick, handle, uid = self._extract_commenter_identity(c_obj)

                has_live = bool(cmt_text or nick or handle or uid or obj_cid)
                if not has_live:
                    continue

                if kw_cmt and not self.matches_comment_keyword(cmt_text, kw_cmt):
                    continue

                cid_exact = bool(expected_cid and obj_cid and expected_cid == obj_cid) or (
                    top_cid_matched and not was_list
                )
                rec_id = {"user_name": nick, "user_unique_id": handle, "user_uid": uid}
                target_locked = bool(
                    locked_profile
                    and locked_profile.get("confident")
                    and (self.only_target_user or self.manual_target_kw)
                )
                user_matches_target = (
                    self._matches_target_profile(rec_id, locked_profile)
                    if target_locked
                    else False
                )

                if cid_exact and (not target_locked or user_matches_target):
                    priority = 5
                elif cid_exact and target_locked and not user_matches_target:
                    priority = 4
                elif user_matches_target:
                    priority = 3
                elif not target_locked:
                    if expected_cid and obj_cid and expected_cid != obj_cid:
                        continue
                    priority = 2
                else:
                    continue

                prev = best_by_pos.get(pos)
                if prev is not None and prev[0] >= priority:
                    continue

                vid_id = api_vid_id or meta_snap.get("video_id", "")
                cmt_id = obj_cid or expected_cid
                canonical_url = meta_snap.get("canonical_url") or resolved_from_api or orig_url

                is_reply = self._detect_is_reply(
                    c_obj,
                    source_tag="NESTED-REP" if c_obj.get("_nested_reply") else "",
                    url_is_reply=bool(meta_snap.get("url_is_reply") or payload_url_reply),
                )
                if not is_reply and not was_list:
                    is_reply = self._detect_is_reply(
                        payload,
                        url_is_reply=bool(meta_snap.get("url_is_reply") or payload_url_reply),
                    )

                video_ts = video_ts_top or meta_snap.get("video_ts") or self._timestamp_from_snowflake(vid_id)
                cmt_ts = None
                for ck in (
                    "create_time",
                    "comment_time",
                    "cmt_time",
                    "ctime",
                    "time",
                    "timestamp",
                    "created_at",
                    "date",
                    "comment_date",
                ):
                    raw_c = self._deep_find_first(c_obj if was_list else payload, (ck,))
                    cmt_ts = self._normalize_timestamp(raw_c)
                    if cmt_ts is not None:
                        break
                if cmt_ts is None:
                    cmt_ts = meta_snap.get("cmt_ts") or self._timestamp_from_snowflake(cmt_id)

                status, reason, time_summary, diff_hours = self._evaluate_time_rule(
                    video_ts, cmt_ts, max_hours
                )
                rec = {
                    "idx": orig_idx,
                    "url": orig_url,
                    "canonical_url": canonical_url,
                    "user_name": nick or handle,
                    "user_unique_id": handle,
                    "user_uid": uid,
                    "cid_matched": cid_exact,
                    "is_reply": is_reply,
                    "content": cmt_text,
                    "raw_status": status,
                    "status": "SKIPPED_USER" if priority == 4 else status,
                    "reason": reason,
                    "time_summary": time_summary,
                    "diff_hours": diff_hours,
                    **self._format_cmt_date_fields(cmt_ts),
                    "source": f"API-{fetch_mode}",
                }
                best_by_pos[pos] = (priority, rec)

                if priority >= 3:
                    finalized_positions.add(pos)
                    if on_finalized_cb is not None:
                        on_finalized_cb(rec)

        def handle_json_line(raw_str):
            line = raw_str.strip()
            if not line or line.startswith(":"):
                return
            if line.startswith("data:"):
                line = line[5:].strip()
            if not line or line == "[DONE]":
                return
            try:
                parsed = json.loads(line)
            except Exception:
                return
            for rec_obj in self._unpack_json_records(parsed):
                process_payload(rec_obj)

        for attempt in range(2):
            if self.stop_event.is_set():
                break
            resp = None
            try:
                resp = sess.post(
                    CHECKCMT_ENDPOINT,
                    data=body_bytes,
                    headers=headers,
                    timeout=140,
                    stream=True,
                )
                if resp.status_code in (429, 500, 502, 503, 504):
                    self._emit_raw(f"[HTTP {resp.status_code} retry {attempt + 1}] ({fetch_mode})")
                    if attempt == 0 and not self.stop_event.wait(1.2):
                        continue
                    break
                if resp.status_code != 200:
                    self._emit_raw(f"[HTTP {resp.status_code}] ({fetch_mode}) {(resp.text or '')[:260]}")
                    break

                byte_buf = bytearray()
                for chunk in resp.iter_content(chunk_size=4096):
                    if self.stop_event.is_set():
                        break
                    if not chunk:
                        continue
                    if isinstance(chunk, str):
                        chunk = chunk.encode("utf-8", errors="replace")
                    byte_buf.extend(chunk)
                    while True:
                        nl_idx = byte_buf.find(b"\n")
                        if nl_idx == -1:
                            break
                        raw_bytes = bytes(byte_buf[:nl_idx])
                        del byte_buf[: nl_idx + 1]
                        raw_line = raw_bytes.decode("utf-8", errors="replace").strip()
                        if raw_line:
                            self._emit_raw(raw_line)
                            handle_json_line(raw_line)

                if byte_buf and not self.stop_event.is_set():
                    tail_line = bytes(byte_buf).decode("utf-8", errors="replace").strip()
                    if tail_line:
                        self._emit_raw(tail_line)
                        handle_json_line(tail_line)
                break
            except Exception as exc:
                self._emit_raw(f"[EXCEPTION {fetch_mode} #{attempt + 1}] {type(exc).__name__}: {exc}")
                if attempt == 0 and not self.stop_event.wait(1.0):
                    continue
                break
            finally:
                if resp is not None:
                    try:
                        resp.close()
                    except Exception:
                        pass

        out = {}
        for pos, (_prio, rec) in best_by_pos.items():
            out[rec["idx"]] = rec
            if pos not in finalized_positions and on_finalized_cb is not None:
                on_finalized_cb(rec)
        return out

    # --- PIPELINE ORCHESTRATION ---

    @staticmethod
    def _make_smart_batches(items, meta_map, default_batch_size):
        resolved_list = []
        unresolved_list = []
        for pair in items:
            o_idx = pair[0]
            if meta_map.get(o_idx, {}).get("video_id"):
                resolved_list.append(pair)
            else:
                unresolved_list.append(pair)

        batches = [
            resolved_list[i : i + default_batch_size]
            for i in range(0, len(resolved_list), default_batch_size)
        ]
        for u_pair in unresolved_list:
            batches.append([u_pair])
        return batches

    @staticmethod
    def _cancel_futures(futs):
        for f in futs:
            f.cancel()

    def run(self, indexed_links):
        workers = max(1, min(4, int(self.params.get("workers", 2))))
        batch_size = max(1, min(25, int(self.params.get("batch_size", 10))))
        scan_depth = max(10, min(300, int(self.params.get("scan_depth", 100))))
        raw_cookie = self.normalize_cookie_input(self.params.get("raw_cookie", ""))
        sessionid_val = self.extract_sessionid(raw_cookie)
        proxy_val = str(self.params.get("proxy", "") or "").strip()
        kw_nick = self.manual_target_kw
        kw_cmt = str(self.params.get("kw_cmt", "") or "").strip()
        auto_retry = bool(self.params.get("auto_retry", True))
        max_hours = float(self.params.get("max_hours", 24))
        total_all = len(indexed_links)

        if kw_nick:
            self.target_user_profile = {
                "mode": "manual",
                "kw_norm": self.norm_identity(kw_nick),
                "display": kw_nick,
                "api_kw": kw_nick,
                "api_token": self.extract_safe_search_token(kw_nick),
                "signature": ("manual", self.norm_identity(kw_nick)),
                "confident": True,
            }
            self.event_queue.put(("user_profile", self._serialize_profile(self.target_user_profile)))

        proxy_dict = self.format_proxy_dict(proxy_val)
        done_lock = threading.Lock()
        resolved_results = {}

        def set_stage(msg):
            with done_lock:
                cur_done = len(resolved_results)
            self.event_queue.put(("stage", {"message": msg, "completed": cur_done, "total": total_all}))

        def emit_record(rec):
            with done_lock:
                resolved_results[rec["idx"]] = rec
                cur_done = len(resolved_results)
            self.event_queue.put(("record", {"record": rec, "completed": cur_done, "total": total_all}))

        def refresh_worker_target_profile(is_final=False):
            with done_lock:
                snap = list(resolved_results.values())
            prof = self._compute_target_user_profile_from_records(snap, is_final=is_final)
            with self.target_user_lock:
                if prof and (prof.get("confident") or is_final):
                    old_sig = self.target_user_profile.get("signature") if self.target_user_profile else None
                    self.target_user_profile = prof
                    if prof.get("signature") != old_sig:
                        self.event_queue.put(("user_profile", self._serialize_profile(prof)))
                return self.target_user_profile

        try:
            valid_items = []
            for orig_idx, raw_u in indexed_links:
                u = raw_u.strip()
                if not u.startswith(("http://", "https://")):
                    u = "https://" + u
                if not TIKTOK_URL_RE.match(u):
                    emit_record(
                        {
                            "idx": orig_idx,
                            "url": raw_u,
                            "canonical_url": raw_u,
                            "user_name": "",
                            "user_unique_id": "",
                            "user_uid": "",
                            "cid_matched": False,
                            "is_reply": False,
                            "content": "",
                            "raw_status": "DEAD",
                            "status": "DEAD",
                            "reason": "Sai định dạng link TikTok",
                            "time_summary": "",
                            "diff_hours": None,
                        }
                    )
                else:
                    valid_items.append((orig_idx, raw_u))

            if not valid_items or self.stop_event.is_set():
                return

            set_stage(f"Tầng 1-2/4: Giải mã {len(valid_items)} link & tra thẳng TikTok API...")
            meta_map = {}
            initial_locked = refresh_worker_target_profile()

            def resolve_and_direct(item_pair):
                o_idx, r_url = item_pair
                if self.stop_event.is_set():
                    return o_idx, {"orig_url": r_url}, None
                meta = self._resolve_single_link_metadata(r_url, proxy_dict=proxy_dict)
                direct_rec = None
                if not self.stop_event.is_set():
                    direct_rec = self._fetch_comment_direct_tiktok(
                        o_idx,
                        r_url,
                        meta,
                        raw_cookie,
                        proxy_dict,
                        max_hours,
                        locked_profile=initial_locked,
                        kw_cmt=kw_cmt,
                    )
                return o_idx, meta, direct_rec

            resolve_workers = min(12, max(4, len(valid_items)))
            with ThreadPoolExecutor(max_workers=resolve_workers) as pool:
                futs = [pool.submit(resolve_and_direct, pair) for pair in valid_items]
                done_resolve = 0
                for fut in as_completed(futs):
                    if self.stop_event.is_set():
                        self._cancel_futures(futs)
                        break
                    try:
                        o_idx, meta, direct_rec = fut.result()
                        meta_map[o_idx] = meta
                        done_resolve += 1
                        if direct_rec is not None:
                            emit_record(direct_rec)
                        if done_resolve % 3 == 0 or done_resolve == len(valid_items):
                            set_stage(
                                f"Tầng 1-2/4: Giải mã {done_resolve}/{len(valid_items)} "
                                f"(Khớp trực tiếp: {len(resolved_results)})"
                            )
                    except Exception:
                        pass

            if self.stop_event.is_set():
                return

            locked_profile = refresh_worker_target_profile()
            remaining = [(i, u) for (i, u) in valid_items if i not in resolved_results]

            # Probe first links to auto-detect target user
            if (
                remaining
                and self.only_target_user
                and not kw_nick
                and not (locked_profile and locked_profile.get("confident"))
            ):
                probe_count = min(6, len(remaining))
                probe_batch = remaining[:probe_count]
                set_stage(f"Đang thăm dò {probe_count} link đầu để nhận diện User mục tiêu...")
                for pb in self._make_smart_batches(probe_batch, meta_map, 3):
                    if self.stop_event.is_set():
                        break
                    probe_out = self._query_checkcmt_batch(
                        batch_items=pb,
                        meta_map=meta_map,
                        sessionid_val=sessionid_val,
                        proxy_val=proxy_val,
                        kw_nick="",
                        kw_cmt=kw_cmt,
                        fetch_mode="DATE",
                        comments_per_link=max(50, scan_depth),
                        use_orig_url=False,
                        max_hours=max_hours,
                        locked_profile=None,
                        on_finalized_cb=None,
                    )
                    for rec in probe_out.values():
                        emit_record(rec)
                    locked_profile = refresh_worker_target_profile()
                    if locked_profile and locked_profile.get("confident"):
                        break

                remaining = [(i, u) for (i, u) in valid_items if i not in resolved_results]
                if remaining and locked_profile and locked_profile.get("confident") and not self.direct_api_disabled:
                    no_cid_items = [
                        (i, u) for (i, u) in remaining
                        if meta_map.get(i, {}).get("video_id") and not meta_map.get(i, {}).get("comment_id")
                    ]
                    if no_cid_items:
                        set_stage(
                            f"Tầng 2B: Tra nhanh TikTok Direct cho {len(no_cid_items)} link theo User..."
                        )
                        with ThreadPoolExecutor(max_workers=min(6, len(no_cid_items))) as pool:
                            futs = [
                                pool.submit(
                                    self._fetch_comment_direct_tiktok,
                                    i,
                                    u,
                                    meta_map[i],
                                    raw_cookie,
                                    proxy_dict,
                                    max_hours,
                                    locked_profile,
                                    kw_cmt,
                                )
                                for (i, u) in no_cid_items
                            ]
                            for fut in as_completed(futs):
                                if self.stop_event.is_set():
                                    self._cancel_futures(futs)
                                    break
                                try:
                                    rec = fut.result()
                                    if rec is not None:
                                        emit_record(rec)
                                except Exception:
                                    pass

            if self.stop_event.is_set():
                return

            locked_profile = refresh_worker_target_profile()
            remaining = [(i, u) for (i, u) in valid_items if i not in resolved_results]

            full_kw = kw_nick or (
                locked_profile.get("api_kw", "")
                if (self.only_target_user and locked_profile and locked_profile.get("confident"))
                else ""
            )
            safe_token_kw = (
                locked_profile.get("api_token", "")
                if (locked_profile and locked_profile.get("confident"))
                else self.extract_safe_search_token(full_kw)
            )

            # Tier 3 (Phase A)
            if remaining:
                pass_a_kw = kw_nick if kw_nick else (safe_token_kw or full_kw)
                kw_label = f" | Lọc: {pass_a_kw}" if pass_a_kw else ""
                set_stage(
                    f"Tầng 3/4 (Pha A): Quét {len(remaining)} link trên checkcmt.cc (DATE, sâu {scan_depth}{kw_label})..."
                )
                batches = self._make_smart_batches(remaining, meta_map, batch_size)
                with ThreadPoolExecutor(max_workers=workers) as pool:
                    futs = [
                        pool.submit(
                            self._query_checkcmt_batch,
                            b,
                            meta_map,
                            sessionid_val,
                            proxy_val,
                            pass_a_kw,
                            kw_cmt,
                            "DATE",
                            scan_depth,
                            False,
                            max_hours,
                            locked_profile,
                            emit_record,
                        )
                        for b in batches
                    ]
                    for fut in as_completed(futs):
                        if self.stop_event.is_set():
                            self._cancel_futures(futs)
                            break
                        try:
                            fut.result()
                        except Exception:
                            pass

            if self.stop_event.is_set():
                return

            locked_profile = refresh_worker_target_profile()
            if not full_kw and self.only_target_user and locked_profile and locked_profile.get("confident"):
                full_kw = locked_profile.get("api_kw", "")
                safe_token_kw = locked_profile.get("api_token", "")

            # Tier 4 (Phase B & C)
            missed = [(i, u) for (i, u) in valid_items if i not in resolved_results]
            if missed and auto_retry and not self.stop_event.is_set():
                retry_depth = max(scan_depth * 2, 200)
                pass_b_kw = safe_token_kw or full_kw
                set_stage(
                    f"Tầng 4/4 (Pha B): Quét sâu lại {len(missed)} link trượt (TOP, sâu {retry_depth})..."
                )
                retry_batches = self._make_smart_batches(missed, meta_map, min(6, batch_size))
                with ThreadPoolExecutor(max_workers=min(workers, 2)) as pool:
                    futs = [
                        pool.submit(
                            self._query_checkcmt_batch,
                            b,
                            meta_map,
                            sessionid_val,
                            proxy_val,
                            pass_b_kw,
                            kw_cmt,
                            "TOP",
                            retry_depth,
                            False,
                            max_hours,
                            locked_profile,
                            emit_record,
                        )
                        for b in retry_batches
                    ]
                    for fut in as_completed(futs):
                        if self.stop_event.is_set():
                            self._cancel_futures(futs)
                            break
                        try:
                            fut.result()
                        except Exception:
                            pass

                still_missed = [(i, u) for (i, u) in valid_items if i not in resolved_results]
                if still_missed and not self.stop_event.is_set():
                    set_stage(
                        f"Tầng 4/4 (Pha C cứu cuối): Quét {len(still_missed)} link bằng link gốc & lọc cục bộ..."
                    )
                    rescue_batches = self._make_smart_batches(still_missed, meta_map, 3)
                    with ThreadPoolExecutor(max_workers=min(workers, 2)) as pool:
                        futs = [
                            pool.submit(
                                self._query_checkcmt_batch,
                                b,
                                meta_map,
                                sessionid_val,
                                proxy_val,
                                "",
                                kw_cmt,
                                "DATE",
                                retry_depth,
                                True,
                                max_hours,
                                locked_profile,
                                emit_record,
                            )
                            for b in rescue_batches
                        ]
                        for fut in as_completed(futs):
                            if self.stop_event.is_set():
                                self._cancel_futures(futs)
                                break
                            try:
                                fut.result()
                            except Exception:
                                pass

            if not self.stop_event.is_set():
                for orig_idx, orig_url in valid_items:
                    if orig_idx not in resolved_results:
                        meta = meta_map.get(orig_idx, {})
                        emit_record(
                            {
                                "idx": orig_idx,
                                "url": orig_url,
                                "canonical_url": meta.get("canonical_url") or orig_url,
                                "user_name": "",
                                "user_unique_id": "",
                                "user_uid": "",
                                "cid_matched": False,
                                "is_reply": False,
                                "content": "",
                                "raw_status": "DEAD",
                                "status": "DEAD",
                                "reason": "Không tìm thấy cmt của user mục tiêu / Đã bị xóa",
                                "time_summary": "",
                                "diff_hours": None,
                            }
                        )
            refresh_worker_target_profile(is_final=True)
        except Exception as exc:
            self.event_queue.put(("error", {"message": f"{type(exc).__name__}: {exc}"}))
        finally:
            with done_lock:
                final_done = len(resolved_results)
            self.event_queue.put(
                ("done", {"completed": final_done, "total": total_all, "stopped": self.stop_event.is_set()})
            )
