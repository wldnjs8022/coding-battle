# 제출한 Java 코드를 컴파일하고 실행하는 채점 이미지. 설명은 README.md에 있다.
# 만들기: ./gradlew :judge-core:buildJudgeImage  (태그 coding-battle/judge-java:1)
FROM eclipse-temurin:21-jdk

# 컨테이너 안에서 도는 runner를 이미지를 만들 때 한 번 컴파일해 둔다.
COPY runner/ /opt/judge-runner/src/
RUN javac -encoding UTF-8 -d /opt/judge-runner/classes /opt/judge-runner/src/*.java

# runner는 root로 돈다(USER를 따로 정하지 않는다). 다만 DockerJudge가 특권을 SETUID, SETGID, KILL 셋만 남기고
# 모두 뺀 채로 컨테이너를 만든다. 제출 코드는 runner가 setpriv로 nobody(65534)로 바꿔서 띄운다(README.md 참고).
#   -XX:+DisableAttachMechanism  다른 프로세스가 Attach API로 runner JVM에 붙어 코드를 심지 못하게 한다
#   -XX:+DisplayVMOutputToStderr JVM이 스스로 찍는 메시지(스레드 덤프 등)가 결과를 보내는 stdout에 섞이지 않게 한다
WORKDIR /tmp
ENTRYPOINT ["/opt/java/openjdk/bin/java", \
            "-Xmx64m", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-XX:-UsePerfData", \
            "-XX:+DisableAttachMechanism", "-XX:+DisplayVMOutputToStderr", \
            "-cp", "/opt/judge-runner/classes", "com.codingbattle.judge.runner.JudgeRunner"]
