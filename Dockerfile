FROM eclipse-temurin:21-jre
WORKDIR /app
RUN groupadd --system app && useradd --system --gid app app
COPY --chown=app:app target/complaint-agent-assistant-0.1.0-SNAPSHOT.jar /app/application.jar
USER app
ENV SERVER_ADDRESS=0.0.0.0
EXPOSE 8088
ENTRYPOINT ["java", "-jar", "/app/application.jar", "--spring.config.additional-location=optional:file:/app/config/"]
