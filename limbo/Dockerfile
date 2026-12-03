FROM eclipse-temurin:25-jre
ARG NANOLIMBO_VERSION=v1.14.0
WORKDIR /limbo
ADD https://github.com/Nan1t/NanoLimbo/releases/download/${NANOLIMBO_VERSION}/NanoLimbo.jar /limbo/NanoLimbo.jar
RUN useradd -r -u 10002 limbo && chown -R limbo /limbo
USER limbo
EXPOSE 25565
CMD ["java", "-Xms64m", "-Xmx256m", "-jar", "/limbo/NanoLimbo.jar"]
