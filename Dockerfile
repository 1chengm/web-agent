# web-agent 后端镜像（多阶段）：Maven 3.9 + JDK 21 构建 → JRE 21 + Docker CLI（用于调用宿主机 Docker 启构建沙箱）
# 构建上下文 = 仓库根目录
FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY .mvn/ci-settings.xml .mvn/ci-settings.xml
# 必须复制 lombok.config，确保 Lombok 将 @Qualifier 拷贝到 @RequiredArgsConstructor 构造器参数上
COPY lombok.config .
COPY pom.xml .
COPY src ./src
COPY builder-image/template ./builder-image/template
RUN mvn -B -s .mvn/ci-settings.xml -DskipTests package

# 仅提取静态 docker CLI 客户端（约 40MB），避免运行期 apt-get 膨胀或源抖动
FROM docker:27-cli AS docker-cli

FROM eclipse-temurin:21-jre
ENV TZ=Asia/Shanghai
ENV LANG=C.UTF-8
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75 -Duser.timezone=Asia/Shanghai"
WORKDIR /app
COPY --from=docker-cli /usr/local/bin/docker /usr/local/bin/docker
COPY --from=build /build/target/*.jar /app/app.jar
EXPOSE 8080
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
