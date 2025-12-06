FROM eclipse-temurin:19-jdk-alpine
WORKDIR /app
COPY auth/build/libs/auth-all-1.0-SNAPSHOT.jar ./auth.jar
EXPOSE 8090
CMD ["java", "-jar", "auth.jar"]
