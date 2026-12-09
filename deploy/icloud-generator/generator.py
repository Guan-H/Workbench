"""Internal Apple Hide My Email client, adapted from hidemyemail-generator 1f3a273 (MIT)."""

import hmac
import http.client
import json
import math
import os
import re
import ssl
from datetime import datetime, timezone
from email.utils import parsedate_to_datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path


REGIONS = {"global": "icloud.com", "china": "icloud.com.cn"}
MAX_RESPONSE = 2 * 1024 * 1024
MAX_RETRY_SECONDS = 2_147_483_647
TLS = ssl.create_default_context()
PARTITION = re.compile(r"[0-9]{1,4}")
ANONYMOUS_ID = re.compile(r"[A-Za-z0-9_-]{1,128}")
ADDRESS = re.compile(r"[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]{1,64}@[A-Za-z0-9.-]{1,189}")
WEB_QUERY = "?clientBuildNumber=2626Build17&clientMasteringNumber=2626Build17&clientId=&dsid="
LIST_PATH = "/v2/hme/list" + WEB_QUERY


class AppleError(Exception):
    def __init__(self, code, retry_after=None):
        self.code = code
        self.retry_after = retry_after


def apple_host(region, partition=None):
    suffix = REGIONS.get(region)
    if suffix is None:
        raise AppleError("invalid_request")
    if partition is None:
        return f"setup.{suffix}"
    if not isinstance(partition, str) or not PARTITION.fullmatch(partition):
        raise AppleError("invalid_request")
    return f"p{partition}-maildomainws.{suffix}"


def retry_after_seconds(value):
    value = value.strip()
    if value.isascii() and value.isdigit():
        digits = value.lstrip("0") or "0"
        return MAX_RETRY_SECONDS if len(digits) > 10 else min(int(digits), MAX_RETRY_SECONDS)
    try:
        retry_at = parsedate_to_datetime(value)
        if retry_at.tzinfo is None:
            retry_at = retry_at.replace(tzinfo=timezone.utc)
        wait = math.ceil((retry_at - datetime.now(timezone.utc)).total_seconds())
        return min(wait, MAX_RETRY_SECONDS) if wait > 0 else None
    except (TypeError, ValueError, OverflowError):
        return None


def apple_request(region, cookie, method, path, *, partition=None, payload=None):
    host = apple_host(region, partition)
    origin = f"https://www.{REGIONS[region]}"
    headers = {
        "Origin": origin,
        "Referer": origin + "/",
        "Cookie": cookie,
        "User-Agent": "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/150.0.0.0 Safari/537.36",
        "Accept": "application/json, text/plain, */*",
        "Content-Type": "text/plain",
    }
    connection = http.client.HTTPSConnection(host, timeout=12, context=TLS)
    try:
        # HTTPSConnection issues exactly one request and never follows redirects.
        connection.request(method, path, json.dumps(payload) if payload is not None else None, headers)
        response = connection.getresponse()
        if response.status == 429:
            raise AppleError("rate_limited", retry_after_seconds(response.getheader("Retry-After", "")))
        if response.status in (401, 403, 421, 450):
            raise AppleError("auth_required")
        if not 200 <= response.status < 300:
            raise AppleError("upstream_unavailable")
        body = response.read(MAX_RESPONSE + 1)
        if len(body) > MAX_RESPONSE:
            raise AppleError("upstream_unavailable")
        data = json.loads(body)
        if not isinstance(data, dict):
            raise AppleError("upstream_unavailable")
        return data
    except (OSError, http.client.HTTPException, ValueError, RecursionError):
        raise AppleError("upstream_unavailable") from None
    finally:
        connection.close()


def account(region, cookie):
    data = apple_request(region, cookie, "GET", "/setup/ws/1/validate")
    details = data.get("dsInfo")
    if not isinstance(details, dict) or not details.get("dsid"):
        raise AppleError("auth_required")
    if not details.get("isHideMyEmailFeatureAvailable"):
        raise AppleError("unavailable")
    identity = str(details["dsid"])
    partition = maildomain_partition(region, data)
    try:
        list_addresses(region, partition, cookie)
    except AppleError as error:
        if error.code == "upstream_unavailable":
            raise AppleError("maildomain_unavailable") from None
        raise
    return {"identity": identity, "partition": partition}


def maildomain_partition(region, data):
    services = data.get("webservices")
    maildomain = services.get("maildomainws") if isinstance(services, dict) else None
    url = maildomain.get("url") if isinstance(maildomain, dict) else None
    if isinstance(url, str):
        service = re.fullmatch(r"https://p([0-9]{1,4})-maildomainws\.(icloud\.com(?:\.cn)?)/?", url)
        if service:
            if service.group(2) != REGIONS[region]:
                raise AppleError("region_mismatch")
            return service.group(1)
    partition = str(data.get("userPartition", ""))
    if not PARTITION.fullmatch(partition):
        raise AppleError("maildomain_unavailable")
    return partition


def list_addresses(region, partition, cookie):
    result = hme_result(apple_request(region, cookie, "GET", LIST_PATH, partition=partition))
    entries = result.get("hmeEmails")
    if not isinstance(entries, list):
        raise AppleError("upstream_unavailable")
    return entries


def directory_entry(entry):
    if not isinstance(entry, dict):
        raise AppleError("upstream_unavailable")
    anonymous_id, address, active = (entry.get(key) for key in ("anonymousId", "hme", "isActive"))
    if (not isinstance(anonymous_id, str) or not ANONYMOUS_ID.fullmatch(anonymous_id)
            or not isinstance(address, str) or not ADDRESS.fullmatch(address) or type(active) is not bool):
        raise AppleError("upstream_unavailable")
    label, note, forward_to = (entry.get(key) or "" for key in ("label", "note", "forwardToEmail"))
    if not all(isinstance(value, str) for value in (label, note, forward_to)):
        raise AppleError("upstream_unavailable")
    created = entry.get("createTimestamp")
    return {"id": anonymous_id, "address": address.lower(), "label": label[:256], "note": note[:1024],
            "forwardTo": forward_to[:254], "createdAt": created if type(created) is int and 0 <= created <= 253402300799999 else None,
            "state": "active" if active else "inactive"}


def change_address(action, data, region, partition, cookie):
    anonymous_id, identity = data.get("anonymousId"), data.get("identity")
    if (not isinstance(anonymous_id, str) or not ANONYMOUS_ID.fullmatch(anonymous_id)
            or not isinstance(identity, str) or not re.fullmatch(r"[0-9]{1,32}", identity)):
        raise AppleError("invalid_request")
    response = apple_request(region, cookie, "POST", "/v1/hme" + action + WEB_QUERY + identity,
                             partition=partition, payload={"anonymousId": anonymous_id})
    if response.get("success") is not True:
        hme_result(response)
    return {"changed": True}


def hme_result(data):
    result = data.get("result")
    if data.get("success") is True and isinstance(result, dict):
        return result
    error = data.get("error")
    number = error if isinstance(error, (int, str)) else data.get("errorCode")
    if not isinstance(error, dict):
        error = {}
    if str(error.get("errorCode", error.get("code", number))) == "-41015":
        delay = error.get("retryAfter", data.get("retryAfter"))
        raise AppleError("rate_limited", math.ceil(delay) if type(delay) in (int, float) and 0 < delay <= MAX_RETRY_SECONDS else None)
    message = str(error.get("errorMessage", error.get("message", data.get("reason", "")))).lower()
    if "webauth" in message or "not authenticated" in message or "session expired" in message:
        raise AppleError("auth_required")
    raise AppleError("upstream_unavailable")


def operation(action, data):
    region = data.get("region")
    cookie = data.get("cookie")
    if region not in REGIONS or not isinstance(cookie, str) or not 1 <= len(cookie) <= 16384:
        raise AppleError("invalid_request")
    if not cookie.isascii() or any(ord(char) < 32 or ord(char) == 127 for char in cookie):
        raise AppleError("invalid_request")
    if action == "/account":
        return account(region, cookie)

    partition = data.get("partition")
    apple_host(region, partition)
    if partition is None:
        raise AppleError("invalid_request")
    if action == "/directory":
        return {"items": [directory_entry(entry) for entry in list_addresses(region, partition, cookie)]}
    if action in {"/deactivate", "/delete"}:
        return change_address(action, data, region, partition, cookie)
    if action == "/generate":
        result = hme_result(apple_request(region, cookie, "POST", "/v1/hme/generate" + WEB_QUERY,
                             partition=partition, payload={"langCode": "zh-cn" if region == "china" else "en-us"}))
        address = result.get("hme")
        if not isinstance(address, str) or not ADDRESS.fullmatch(address):
            raise AppleError("upstream_unavailable")
        return {"address": address.lower()}

    address = data.get("address")
    if not isinstance(address, str) or not ADDRESS.fullmatch(address):
        raise AppleError("invalid_request")
    if action == "/lookup":
        entries = list_addresses(region, partition, cookie)
        return {"found": any(isinstance(entry, dict) and str(entry.get("hme", "")).lower() == address
                             and entry.get("isActive") is True for entry in entries)}

    label = data.get("label")
    if action != "/reserve" or not isinstance(label, str) or not 1 <= len(label) <= 64:
        raise AppleError("invalid_request")
    response = apple_request(region, cookie, "POST", "/v1/hme/reserve" + WEB_QUERY, partition=partition,
                             payload={"hme": address, "label": label, "note": ""})
    if response.get("success") is not True:
        hme_result(response)
    return {"reserved": True}


class Handler(BaseHTTPRequestHandler):
    def setup(self):
        self.request.settimeout(18)
        super().setup()

    def log_message(self, *_args):
        pass

    def do_POST(self):
        authorization = self.headers.get("Authorization", "").encode("utf-8")
        if not hmac.compare_digest(authorization, self.server.authorization):
            self.reply(401, {"error": "unauthorized"})
            return
        if self.path not in {"/account", "/generate", "/reserve", "/lookup", "/directory", "/deactivate", "/delete"}:
            self.reply(404, {"error": "invalid_request"})
            return
        try:
            size = int(self.headers.get("Content-Length", "0"))
            if not 0 < size <= 40000:
                raise AppleError("invalid_request")
            data = json.loads(self.rfile.read(size))
            if not isinstance(data, dict):
                raise AppleError("invalid_request")
            self.reply(200, operation(self.path, data))
        except AppleError as error:
            self.reply(200, {"error": error.code, "retryAfter": error.retry_after})
        except (OSError, ValueError, TypeError, AttributeError, RecursionError):
            self.reply(400, {"error": "invalid_request"})

    def reply(self, status, payload):
        data = json.dumps(payload).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(data)


def main():
    token_file = os.environ.get("HME_GENERATOR_TOKEN_FILE", "/run/secrets/hme_generator_token")
    token = Path(token_file).read_bytes().strip()
    if not re.fullmatch(rb"[A-Za-z0-9_-]{32,128}", token):
        raise SystemExit("Generator token must contain 32–128 URL-safe characters")
    host = os.environ.get("HME_GENERATOR_BIND", "127.0.0.1")
    port = int(os.environ.get("HME_GENERATOR_PORT", "8097"))
    with ThreadingHTTPServer((host, port), Handler) as server:
        server.authorization = b"Bearer " + token
        server.serve_forever()


if __name__ == "__main__":
    main()
