#!/usr/bin/env bash
# End-to-end check of the packaged application against a local stand-in model.
#
# Starts scripts/mock-model-server.py and the jar, both on 127.0.0.1, sends two
# conversations through the real HTTP interface and checks what came out and
# what the application actually sent to the "model". No API key and no quota
# are involved: the model endpoint is the stand-in.
#
# Usage: scripts/smoke-test.sh          (build the jar first: mvn -DskipTests package)
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
JAR="$PROJECT_DIR/target/conversation-title-agent-0.1.0.jar"
MOCK_PORT="${MOCK_PORT:-18089}"
APP_PORT="${APP_PORT:-18090}"

if [ ! -f "$JAR" ]; then
    echo "jar not found: $JAR" >&2
    echo "build it first: mvn -DskipTests package" >&2
    exit 1
fi
if ! command -v java >/dev/null 2>&1; then
    echo "java not found on PATH (JDK 17+)" >&2
    exit 1
fi
if ! command -v python3 >/dev/null 2>&1; then
    echo "python3 not found on PATH" >&2
    exit 1
fi

# The application keeps its H2 file under ./data, so run it from a scratch directory.
WORK_DIR="$(mktemp -d)"
cd "$WORK_DIR"
MOCK_PID=""
APP_PID=""

cleanup() {
    [ -n "$APP_PID" ] && kill "$APP_PID" 2>/dev/null || true
    [ -n "$MOCK_PID" ] && kill "$MOCK_PID" 2>/dev/null || true
    [ -n "$APP_PID" ] && wait "$APP_PID" 2>/dev/null || true
    [ -n "$MOCK_PID" ] && wait "$MOCK_PID" 2>/dev/null || true
    if [ "${SMOKE_KEEP_LOGS:-0}" != "1" ]; then
        rm -rf "$WORK_DIR"
    else
        echo "logs kept in $WORK_DIR"
    fi
}
trap cleanup EXIT

python3 "$PROJECT_DIR/scripts/mock-model-server.py" "$MOCK_PORT" > "$WORK_DIR/mock.log" 2>&1 &
MOCK_PID=$!

# Any non-empty key satisfies Spring AI; the stand-in ignores it.
OPENAI_API_KEY=smoke-test \
OPENAI_BASE_URL="http://127.0.0.1:$MOCK_PORT" \
OPENAI_MODEL=mock-model \
SERVER_PORT="$APP_PORT" \
java -jar "$JAR" > "$WORK_DIR/app.log" 2>&1 &
APP_PID=$!

APP="http://127.0.0.1:$APP_PORT"
curl -s -o /dev/null --retry 60 --retry-delay 1 --retry-connrefused --retry-all-errors "$APP/api/titles?limit=1" \
    || { echo "application did not come up; log:" >&2; cat "$WORK_DIR/app.log" >&2; exit 1; }

post() {
    curl -sS -X POST "$APP/api/titles" -H 'Content-Type: application/json' --data-binary "$1"
}

ZH_ID="11111111-1111-1111-1111-111111111111"
EN_ID="22222222-2222-2222-2222-222222222222"
ZH_TITLE=$(post "{\"conversationId\":\"$ZH_ID\",\"messages\":[
    {\"role\":\"user\",\"content\":\"帮我排查 400 报错\"},
    {\"role\":\"assistant\",\"content\":\"好的，先看请求头。\"}]}")
EN_TITLE=$(post "{\"conversationId\":\"$EN_ID\",\"messages\":[
    {\"role\":\"user\",\"content\":\"How do I paginate a REST API?\"},
    {\"role\":\"assistant\",\"content\":\"Use Pageable in the controller.\"}]}")
STORED=$(curl -sS "$APP/api/titles/$ZH_ID")
SEARCH=$(curl -sS "$APP/api/titles?q=mock")
REQUESTS=$(curl -sS "http://127.0.0.1:$MOCK_PORT/__requests")

python3 - "$ZH_TITLE" "$EN_TITLE" "$STORED" "$SEARCH" "$REQUESTS" <<'CHECK'
import json
import sys

zh, en, stored, search, requests = (json.loads(argument) for argument in sys.argv[1:7])
problems = []


def check(condition, message):
    if not condition:
        problems.append(message)


check(zh.get("title") == "模拟模型返回的标题", "zh title: %r" % zh.get("title"))
check(zh.get("source") == "MODEL", "zh source: %r" % zh.get("source"))
check(zh.get("model") == "mock-model", "zh model: %r" % zh.get("model"))
check(zh.get("messageCount") == 2, "zh messageCount: %r" % zh.get("messageCount"))
check(en.get("title") == "Returned by the mock model", "en title: %r" % en.get("title"))
check(en.get("source") == "MODEL", "en source: %r" % en.get("source"))
check(stored.get("title") == zh.get("title"), "stored title: %r" % stored.get("title"))
check([row["conversationId"] for row in search] == ["22222222-2222-2222-2222-222222222222"],
      "search hits: %r" % [row["title"] for row in search])

check(len(requests) == 2, "the application sent %d model requests, expected 2" % len(requests))
for index, request in enumerate(requests):
    tag = "model request %d" % (index + 1)
    check(request["path"] == "/v1/chat/completions", "%s path: %r" % (tag, request["path"]))
    check(request["model"] == "mock-model", "%s model: %r" % (tag, request["model"]))
    check(request["temperature"] == 0.2, "%s temperature: %r" % (tag, request["temperature"]))
    check(request["thinking"] == {"type": "disabled"}, "%s thinking: %r" % (tag, request["thinking"]))
    check(request["tools"] is None, "%s tools: %r" % (tag, request["tools"]))
    check(request["roles"] == ["system", "user"], "%s roles: %r" % (tag, request["roles"]))
    check(request["content_length_declared"] and not request["chunked"],
          "%s body framing: Content-Length declared=%s chunked=%s"
          % (tag, request["content_length_declared"], request["chunked"]))
check(requests and requests[0]["system_prompt_starts_with"].startswith("你是对话标题归纳助手"),
      "the Chinese conversation did not get the Chinese prompt")
check(len(requests) > 1 and requests[1]["system_prompt_starts_with"].startswith("You write titles"),
      "the English conversation did not get the English prompt")

print("zh conversation -> %r (source=%s, model=%s)" % (zh.get("title"), zh.get("source"), zh.get("model")))
print("en conversation -> %r (source=%s)" % (en.get("title"), en.get("source")))
print("stored title    -> %r" % stored.get("title"))
print("search q=mock   -> %d hit(s)" % len(search))
for index, request in enumerate(requests):
    print("model request %d -> %s model=%s temperature=%s thinking=%s roles=%s"
          % (index + 1, request["path"], request["model"], request["temperature"], request["thinking"],
             request["roles"]))

if problems:
    print("\nSMOKE TEST FAILED:")
    for problem in problems:
        print("  - " + problem)
    sys.exit(1)
print("\nSMOKE TEST PASSED")
CHECK
