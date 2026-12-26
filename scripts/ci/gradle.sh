#!/bin/bash
# gradle.sh TASKS... : Gradle as CI runs it, on a machine that builds once and is thrown away: the parallel collector, and
# as much memory as the job asks for (HEAP, default 2g; lint and the shrinker want 4g). gradle.properties stays for everyone else.
# The Kotlin compiler, a process of its own, gets 3g in those big jobs (it ran out of 1.5g once): 7g of the machine's 16. The test
# jobs keep 1.5g, as the tests need 2g beside it.
[ "${HEAP:-2g}" = 4g ] && KOTLIN=3g || KOTLIN=1536m
exec ./gradlew --no-daemon \
  "-Dorg.gradle.jvmargs=-Xmx${HEAP:-2g} -XX:MaxMetaspaceSize=1g -XX:+UseParallelGC -Dfile.encoding=UTF-8" \
  "-Pkotlin.daemon.jvmargs=-Xmx$KOTLIN -XX:+UseParallelGC" "$@"
