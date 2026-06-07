#!/usr/bin/env sh
set -e
GRADLE_VERSION=9.2.0
GRADLE_DIR="$HOME/.gradle/maikura-gradle-$GRADLE_VERSION"
GRADLE_BIN="$GRADLE_DIR/gradle-$GRADLE_VERSION/bin/gradle"
if [ ! -x "$GRADLE_BIN" ]; then
  echo "Downloading Gradle $GRADLE_VERSION directly..."
  mkdir -p "$GRADLE_DIR"
  if command -v curl >/dev/null 2>&1; then
    curl -L "https://services.gradle.org/distributions/gradle-$GRADLE_VERSION-bin.zip" -o "$GRADLE_DIR/gradle.zip"
  else
    wget -O "$GRADLE_DIR/gradle.zip" "https://services.gradle.org/distributions/gradle-$GRADLE_VERSION-bin.zip"
  fi
  unzip -q -o "$GRADLE_DIR/gradle.zip" -d "$GRADLE_DIR"
  rm "$GRADLE_DIR/gradle.zip"
fi
exec "$GRADLE_BIN" "$@"
