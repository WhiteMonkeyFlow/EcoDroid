#!/usr/bin/env bash
set -euo pipefail

# Ensure required Android SDK packages are installed when sdkmanager is available.
SDK_ROOT="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -n "$SDK_ROOT" ] && command -v sdkmanager >/dev/null 2>&1; then
  MISSING_PACKAGES=()
  [ -d "$SDK_ROOT/platform-tools" ] || MISSING_PACKAGES+=("platform-tools")
  [ -d "$SDK_ROOT/platforms/android-35" ] || MISSING_PACKAGES+=("platforms;android-35")
  [ -d "$SDK_ROOT/build-tools/34.0.0" ] || MISSING_PACKAGES+=("build-tools;34.0.0")

  if [ "${#MISSING_PACKAGES[@]}" -gt 0 ]; then
    yes | sdkmanager --licenses >/dev/null 2>&1 || true
    sdkmanager --install "${MISSING_PACKAGES[@]}"
  fi
fi

# Configure Gradle to use Google's Maven Central mirror to avoid HTTP 429 rate limits.
mkdir -p "${HOME}/.gradle/init.d"
cat > "${HOME}/.gradle/init.d/maven-central-mirror.gradle" <<'EOF'
def mirrorUrl = "https://maven-central.storage-download.googleapis.com/maven2"
def rewriteRepos = { repos ->
    repos.all { repo ->
        if (repo instanceof MavenArtifactRepository) {
            def url = repo.url.toString()
            if (url.startsWith("https://repo.maven.apache.org/maven2") ||
                url.startsWith("https://repo1.maven.org/maven2")) {
                repo.setUrl(mirrorUrl)
            }
        }
    }
}

gradle.beforeSettings { settings ->
    rewriteRepos(settings.pluginManagement.repositories)
    rewriteRepos(settings.dependencyResolutionManagement.repositories)
}

allprojects {
    buildscript {
        rewriteRepos(repositories)
    }
    rewriteRepos(repositories)
}
EOF

# Pre-warm Gradle wrapper, dependencies, and verify the debug APK builds cleanly.
./gradlew --no-daemon assembleDebug
