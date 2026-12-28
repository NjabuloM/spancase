#!/usr/bin/env bash
set -euo pipefail

base=$(node --input-type=module -e "import config from './.vitepress/config.mjs'; console.log(config.base)")
url="http://127.0.0.1:4173${base}"
node_modules/.bin/vitepress preview --host 127.0.0.1 --port 4173 &
server=$!
trap 'kill "$server"' EXIT

home=$(curl -fsS --retry 10 --retry-connrefused --retry-delay 1 "$url")
grep -Fq "href=\"${base}guide/getting-started.html\"" <<< "$home"
grep -Fq "src=\"${base}mark.svg\"" <<< "$home"
guide=$(curl -fsS "${url}guide/getting-started.html")
grep -Fq 'TOO_MANY_CALLS' <<< "$guide"
logo=$(curl -fsS "${url}mark.svg")
grep -Fq '<svg' <<< "$logo"
echo "Verified home, nested guide and logo at $url"
