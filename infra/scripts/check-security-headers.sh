#!/usr/bin/env bash
# Verifies the security headers of a deployment, usage: check-security-headers.sh https://app.example.com
set -u

base="${1:?usage: $0 <base-url>}"
base="${base%/}"
failed=0

expect() {
  local url="$1" header="$2" expected="$3"
  local value
  value="$(curl -sS -o /dev/null -D - "$url" | tr -d '\r' | grep -i "^$header:" | cut -d' ' -f2-)"
  if [[ "$value" == *"$expected"* ]]; then
    echo "ok    $url $header: $value"
  else
    echo "FAIL  $url $header: expected '$expected', got '${value:-<missing>}'"
    failed=1
  fi
}

expect "$base/" "Strict-Transport-Security" "max-age="
expect "$base/" "X-Content-Type-Options" "nosniff"
expect "$base/" "X-Frame-Options" "DENY"
expect "$base/" "Content-Security-Policy" "frame-ancestors 'none'"
expect "$base/" "Content-Security-Policy-Report-Only" "default-src"
expect "$base/api/health" "Content-Security-Policy" "frame-ancestors 'none'"
expect "$base/api/telegram/webapp" "Content-Security-Policy" "https://web.telegram.org"

exit "$failed"
