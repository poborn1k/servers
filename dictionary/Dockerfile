FROM eclipse-temurin:19-jdk-alpine
WORKDIR /app
RUN chmod -R 777 /app
COPY dictionary/build/libs/dictionary-all-1.0-SNAPSHOT.jar ./dictionary.jar
EXPOSE 8090
CMD ["java", "-jar", "dictionary.jar"]
