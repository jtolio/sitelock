#!/bin/sh
# Manage SiteLock on the phone from this computer over adb.
#
#   ./sitelock.sh status
#   ./sitelock.sh add example.com other.org     (a site includes its subdomains;
#                                                use http://host for http-only devices,
#                                                host:port for a specific port)
#   ./sitelock.sh remove example.com
#   ./sitelock.sh set a.com b.org                (replace the whole list)
#   ./sitelock.sh unlock [--expiry=4h]           (unhide browsers and new apps; relocks by
#                                                itself after 4h by default,
#                                                --expiry=30m, --expiry=never)
#   ./sitelock.sh lock                           (re-apply the lockdown; apps installed
#                                                after this are hidden until allowed)
#   ./sitelock.sh allow com.example.app          (unhide apps installed while locked;
#                                                browsers stay hidden)
#   ./sitelock.sh release                        (unlock and stop being device owner)
#   ./sitelock.sh org "JT's phone"               (lock screen: "This device belongs to
#                                                JT's phone"; no name = "your organization")
set -e

usage() { sed -n '2,19p' "$0" | sed 's/^# \{0,1\}//'; exit 1; }

cmd=$1
[ -n "$cmd" ] || usage
shift
case "$cmd" in
  status|lock|release) arg= ;;
  unlock)
    arg=240  # minutes
    for opt; do
      case "$opt" in
        --expiry=never) arg=never; continue ;;
        --expiry=*h) n=${opt#--expiry=}; n=${n%h}; mult=60 ;;
        --expiry=*m) n=${opt#--expiry=}; n=${n%m}; mult=1 ;;
        *) usage ;;
      esac
      case "$n" in ''|*[!0-9]*|0) echo "bad expiry: $opt (use e.g. 4h, 30m or never)" >&2; exit 1 ;; esac
      arg=$((n * mult))
    done
    ;;
  set|add|remove|allow)
    [ $# -gt 0 ] || usage
    arg=$(printf '%s' "$*" | tr ' ' ',')
    case "$arg" in *[!A-Za-z0-9.,:/_-]*) echo "bad characters in: $arg" >&2; exit 1 ;; esac
    ;;
  org)
    arg=$*
    case "$arg" in *[!A-Za-z0-9\ \'.,_-]*) echo "bad characters in: $arg" >&2; exit 1 ;; esac
    # adb shell re-parses the command on the phone, so quote the name for that shell.
    arg="'$(printf '%s' "$arg" | sed "s/'/'\\\\''/g")'"
    ;;
  *) usage ;;
esac

action=$(printf '%s' "$cmd" | tr a-z A-Z)
out=$(adb shell am broadcast -n dev.sitelock/.CommandReceiver -a "dev.sitelock.$action" ${arg:+--es arg "$arg"})
printf '%s\n' "$out" | sed -n 's/.*data="\(.*\)".*/\1/p' | tr ' ' '\n'
printf '%s\n' "$out" | grep -q 'result=-1' || { printf '%s\n' "$out" >&2; exit 1; }
