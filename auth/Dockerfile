FROM eclipse-temurin:19-jdk-alpine
WORKDIR /app
RUN chmod -R 777 /app
COPY auth/build/libs/auth-all-1.0-SNAPSHOT.jar ./auth.jar
EXPOSE 8080
CMD ["java", "-jar", "auth.jar"]
