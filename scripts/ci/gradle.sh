#!/bin/bash
# gradle.sh TASKS... : Gradle as CI runs it, on a machine that builds once and is thrown away: the parallel collector, and
# as much memory as the job asks for (HEAP, default 2g; lint and the shrinker want 4g). gradle.properties stays for everyone else.
exec ./gradlew --no-daemon \
  "-Dorg.gradle.jvmargs=-Xmx${HEAP:-2g} -XX:MaxMetaspaceSize=1g -XX:+UseParallelGC -Dfile.encoding=UTF-8" \
  "-Pkotlin.daemon.jvmargs=-Xmx1536m -XX:+UseParallelGC" "$@"
