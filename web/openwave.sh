#!/bin/sh
# Controls OpenWave on the server:  ./openwave.sh start | stop | status | code | remove
# Everything is in this folder and its Docker volume. Optionally it also manages a marked block in
# an existing Caddy container's config, for a public HTTPS address. Settings go in openwave.env:
#   SITE=openwave.example.duckdns.org
#   CADDYFILE=/path/to/Caddyfile
#   CADDY_CONTAINER=caddy
#   PUBLIC_PORT=443
set -e
export PATH="$PATH:/usr/local/bin:/opt/homebrew/bin"
cd "$(dirname "$0")"

[ -f ./openwave.env ] && . ./openwave.env
SITE="${SITE:-}"
CADDYFILE="${CADDYFILE:-}"
CADDY="${CADDY_CONTAINER:-caddy}"
PUBLIC_PORT="${PUBLIC_PORT:-443}"
BEGIN="# >>> openwave"
END="# <<< openwave"

without_block() {
    awk -v b="$BEGIN" -v e="$END" 'index($0,b)==1{skip=1} !skip{print} index($0,e)==1{skip=0}' "$CADDYFILE" |
        awk '/^$/{blank++; next} {while (blank>0) {print ""; blank--} print}'
}

apply_caddy() {  # $1 = new config; checked before it replaces the old one
    docker cp "$1" "$CADDY:/tmp/Caddyfile.new" >/dev/null
    docker exec "$CADDY" caddy validate --adapter caddyfile --config /tmp/Caddyfile.new >/dev/null 2>&1 ||
        { echo "Caddy rejected the new config; nothing changed." >&2; rm -f "$1"; exit 1; }
    cat "$1" > "$CADDYFILE"  # written in place so the container's file mount sees it
    rm -f "$1"
    # Docker on a Mac can lag behind a file change; reloading too soon would reload the old config.
    tries=0
    until docker exec "$CADDY" cat /etc/caddy/Caddyfile | cmp -s - "$CADDYFILE"; do
        tries=$((tries + 1))
        [ "$tries" -lt 30 ] || { echo "Caddy can't see the new config yet; restart $CADDY." >&2; exit 1; }
        sleep 1
    done
    sleep 1
    docker exec "$CADDY" caddy reload --adapter caddyfile --config /etc/caddy/Caddyfile >/dev/null 2>&1
}

publish() {
    [ -n "$SITE" ] && [ -f "$CADDYFILE" ] || return 0
    grep -q "^$BEGIN" "$CADDYFILE" && return 0
    new=$(mktemp)
    cp "$CADDYFILE" "$new"
    cat >> "$new" <<BLOCK

$BEGIN (managed by openwave.sh)
$SITE {
	tls {
		dns duckdns {env.DUCKDNS_API_TOKEN} {
			override_domain ${SITE#openwave.}
		}
	}
	header Strict-Transport-Security "max-age=31536000"
	reverse_proxy host.docker.internal:8098
}
$END
BLOCK
    apply_caddy "$new"
}

unpublish() {
    [ -f "$CADDYFILE" ] || return 0
    [ -n "$SITE" ] && [ -f "$CADDYFILE" ] || return 0
    grep -q "^$BEGIN" "$CADDYFILE" || return 0
    new=$(mktemp)
    without_block > "$new"
    apply_caddy "$new"
}

case "$1" in
    start)
        docker compose up -d --build
        publish
        if [ -n "$SITE" ] && [ -f "$CADDYFILE" ]; then echo "Running at https://$SITE:$PUBLIC_PORT"
        else echo "Running on this machine at 127.0.0.1:8098. See README.md to publish it with HTTPS."; fi ;;
    stop)
        docker compose stop
        echo "Stopped. Your data is kept; './openwave.sh start' brings it back." ;;
    status)
        docker compose ps ;;
    code)
        docker compose logs openwave | grep "setup code" | tail -1 || echo "Setup is already done." ;;
    remove)
        printf "Delete OpenWave and all its data (playlist, history, downloads)? Type yes: "
        read -r answer
        [ "$answer" = yes ] || { echo "Nothing removed."; exit 1; }
        unpublish
        docker compose down --volumes --rmi local
        here=$(pwd)
        cd "$HOME"
        case "$here" in */openwave-web) rm -rf "$here" ;; *) echo "Delete $here yourself." ;; esac
        echo "OpenWave is removed." ;;
    *)
        echo "Usage: ./openwave.sh start | stop | status | code | remove" ;;
esac
