#!/usr/bin/env bash
# Generates a local release keystore. Never commit keystore/ or its properties.
set -euo pipefail
cd "$(dirname "$0")/.."
umask 077
mkdir -p keystore
if [ -f keystore/omnex-release.jks ] || [ -f keystore/keystore.properties ]; then
  echo "keystore files already exist; remove or back them up before regenerating" >&2
  exit 1
fi

if [ -n "${KEYSTORE_PASSWORD:-}" ]; then
  password="$KEYSTORE_PASSWORD"
else
  read -rsp "New keystore password (6+ characters): " password
  printf '\n'
  read -rsp "Confirm password: " password_confirm
  printf '\n'
  if [ "$password" != "$password_confirm" ]; then
    echo "passwords do not match" >&2
    exit 1
  fi
fi
if [ "${#password}" -lt 6 ]; then
  echo "keystore password must be at least 6 characters" >&2
  exit 1
fi

keytool -genkeypair -v \
  -keystore keystore/omnex-release.jks \
  -alias omnex \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -storepass "$password" -keypass "$password" \
  -dname "CN=OMNEX AR ENGINE, OU=Android, O=OMNEX, L=Local, S=Local, C=US"
cat > keystore/keystore.properties <<EOF
storeFile=keystore/omnex-release.jks
storePassword=$password
keyAlias=omnex
keyPassword=$password
EOF
unset password
echo "local keystore ready: keystore/omnex-release.jks"
