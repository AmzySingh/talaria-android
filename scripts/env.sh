# Source this to build: points JAVA_HOME and ANDROID_HOME at JDK 17 and the Android SDK in the home folder.
export JAVA_HOME="${JAVA_HOME_17:-$HOME/.cache/talaria-tools/jdk17}"
export ANDROID_HOME="${ANDROID_SDK:-$HOME/android-sdk}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$PATH"
