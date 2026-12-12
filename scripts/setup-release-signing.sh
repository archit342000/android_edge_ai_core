#!/usr/bin/env bash
# One-time setup so `./gradlew assembleRelease` signs with this app's release key (docs/release.md).
# Asks for the keystore passwords (not echoed), checks that they open the keystore and that the key is the one the
# published releases are signed with, then writes this app's signing properties (edgeaicore.release.*) to
# ~/.gradle/gradle.properties (outside the repo, mode 600). app/build.gradle.kts reads them; each app has its own
# prefix, so apps never sign with each other's key. With --create and no keystore yet, it creates the key first.
# Run it yourself in a terminal; never pass the passwords as arguments or let an agent type them.
# Usage: scripts/setup-release-signing.sh [--create] [KEYSTORE]   (default $HOME/.keystore/edgeaicore.jks)
set -euo pipefail
umask 077   # the keystore --create makes and the temp files start private

APP=edgeaicore
CREATE=false; [ "${1:-}" = "--create" ] && { CREATE=true; shift; }
KEYSTORE=$(realpath -m "${1:-$HOME/.keystore/edgeaicore.jks}")
# SHA-256 of the certificate that signs the published releases (EXPECT_CERT_SHA256 overrides it). It is empty only in
# an app that has no release key yet; while it is set, --create refuses, because a new key cannot update installs.
RELEASE_CERT_SHA256=${EXPECT_CERT_SHA256:-15:EF:CD:61:A5:52:CB:27:08:D1:C1:ED:82:D6:59:76:2B:5D:05:46:58:A3:25:6F:6F:08:1C:D8:56:84:C9:C4}
PROPS=$HOME/.gradle/gradle.properties
PREFIX=$APP.release

die() { echo "setup-release-signing: $*" >&2; exit 1; }
KEYTOOL=$(command -v keytool || echo "$HOME/android-studio/jbr/bin/keytool")
[ -x "$KEYTOOL" ] || die "keytool not found (it ships with the JDK; Android Studio has one in jbr/bin)"
keytool() { "$KEYTOOL" "$@"; }
# jar and jarsigner (for the key password check) come from the same JDK as keytool.
JDK_BIN=$(dirname "$(realpath "$KEYTOOL")")
for t in jar jarsigner; do [ -x "$JDK_BIN/$t" ] || die "$t not found next to keytool in $JDK_BIN (a full JDK has it)"; done
tmp=$(mktemp -d); trap 'rm -rf -- "$tmp"' EXIT

if [ ! -f "$KEYSTORE" ]; then
  $CREATE || die "keystore not found: $KEYSTORE (run with --create to make a new release key)"
  [ -z "$RELEASE_CERT_SHA256" ] || die "releases are already signed with $RELEASE_CERT_SHA256; a new key cannot update them. Find the keystore instead."
  echo "Creating a new release key for $APP in $KEYSTORE."
  echo "Back up the keystore file and the password: every future release must be signed with this key."
  read -r -s -p "New keystore password (6 characters or more): " STORE_PASS; echo
  read -r -s -p "Repeat it: " again; echo
  [ "$STORE_PASS" = "$again" ] || die "the passwords differ"
  [ "${#STORE_PASS}" -ge 6 ] || die "the password is shorter than 6 characters"
  export STORE_PASS
  mkdir -p "$(dirname "$KEYSTORE")"
  keytool -genkeypair -keystore "$KEYSTORE" -storetype PKCS12 -storepass:env STORE_PASS -alias "$APP" \
    -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=Archit Anand" >/dev/null 2>&1 || die "keytool could not create the key"
  chmod 600 "$KEYSTORE"
  ALIAS=$APP; KEY_PASS=$STORE_PASS
else
  read -r -s -p "Keystore password for $KEYSTORE: " STORE_PASS; echo
  export STORE_PASS
  aliases=$(keytool -list -keystore "$KEYSTORE" -storepass:env STORE_PASS 2>/dev/null | sed -n 's/^\([^,]*\), .*PrivateKeyEntry.*/\1/p') ||
    die "the password does not open the keystore"
  [ -n "$aliases" ] || die "the password does not open the keystore, or it holds no private key"
  if [ "$(printf '%s\n' "$aliases" | wc -l)" -eq 1 ]; then
    ALIAS=$aliases
  else
    printf 'Keys in the keystore:\n%s\n' "$aliases"; read -r -p "Key alias to sign with: " ALIAS
  fi
fi

fingerprint=$(keytool -list -v -keystore "$KEYSTORE" -storepass:env STORE_PASS -alias "$ALIAS" 2>/dev/null | sed -n 's/^[[:space:]]*SHA256: //p' | head -n 1) ||
  true   # an unknown alias fails keytool; the check below says so
[ -n "$fingerprint" ] || die "key '$ALIAS' not found"
if [ -n "$RELEASE_CERT_SHA256" ]; then
  [ "$fingerprint" = "$RELEASE_CERT_SHA256" ] ||
    die "key '$ALIAS' is not the release key (SHA-256 $fingerprint); an APK signed with it cannot update existing installs"
fi

if [ -z "${KEY_PASS:-}" ]; then
  read -r -s -p "Key password for '$ALIAS' (Enter if it is the same as the keystore password): " KEY_PASS; echo
  KEY_PASS=${KEY_PASS:-$STORE_PASS}
fi
export KEY_PASS
# Check the key password by signing a throwaway jar in the temp dir, which reads the key the way the build does.
# (keytool -importkeystore cannot check it: on a PKCS12 keystore it ignores -srckeypass.)
echo check > "$tmp/check.txt"
"$JDK_BIN/jar" cf "$tmp/check.jar" -C "$tmp" check.txt || die "jar could not make the check file"
"$JDK_BIN/jarsigner" -keystore "$KEYSTORE" -storepass:env STORE_PASS -keypass:env KEY_PASS "$tmp/check.jar" "$ALIAS" >/dev/null 2>&1 ||
  die "the key password is wrong"

mkdir -p "$(dirname "$PROPS")"; touch "$PROPS"; chmod 600 "$PROPS"
# android.injected.signing.* would sign every project on this machine with one key: drop them.
grep -q "^android\.injected\.signing\." "$PROPS" && echo "Removing android.injected.signing.* from $PROPS (they apply to every project)."
grep -v -e "^$PREFIX\." -e "^android\.injected\.signing\." "$PROPS" > "$tmp/props" || true
{
  cat "$tmp/props"
  echo "$PREFIX.storeFile=$KEYSTORE"
  echo "$PREFIX.storePassword=${STORE_PASS//\\/\\\\}"
  echo "$PREFIX.keyAlias=$ALIAS"
  echo "$PREFIX.keyPassword=${KEY_PASS//\\/\\\\}"
} > "$PROPS"
chmod 600 "$PROPS"
echo "Saved to $PROPS (mode 600). './gradlew assembleRelease' now signs with key '$ALIAS' (certificate SHA-256 $fingerprint)."
