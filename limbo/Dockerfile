FROM eclipse-temurin:25-jre
ARG NANOLIMBO_VERSION=v1.14.0
WORKDIR /limbo
ARG NANOLIMBO_SHA256=5d821d704271022dff02db6480be35852b071454677c5002a6bc2f022c995113
ADD https://github.com/Nan1t/NanoLimbo/releases/download/${NANOLIMBO_VERSION}/NanoLimbo.jar /limbo/NanoLimbo.jar
# pinned by hash (this jar holds the Velocity forwarding secret); a plain RUN check works with the classic builder too
RUN echo "${NANOLIMBO_SHA256}  /limbo/NanoLimbo.jar" | sha256sum -c -
RUN useradd -r -u 10002 limbo && chown -R limbo /limbo
USER limbo
EXPOSE 25565
CMD ["java", "-Xms64m", "-Xmx256m", "-jar", "/limbo/NanoLimbo.jar"]
