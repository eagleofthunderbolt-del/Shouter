#!/usr/bin/env bash
set -u

for attempt in 1 2 3; do
  echo "Android instrumentation test attempt ${attempt}/3"
  if gradle --no-daemon connectedDebugAndroidTest; then
    exit 0
  else
    status=$?
  fi

  if [ "${attempt}" -lt 3 ]; then
    echo "Instrumentation run failed (exit ${status}); retrying in 15 seconds."
    sleep 15
  fi
done

echo "::error::Android instrumentation tests failed after 3 attempts."
exit 1
