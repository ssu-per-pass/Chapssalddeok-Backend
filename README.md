# Fiterview-Backend

This project was created using the [Ktor Project Generator](https://start.ktor.io).

Here are some useful links to get you started:

* [Ktor Documentation](https://ktor.io/docs/home.html)
* [Ktor GitHub page](https://github.com/ktorio/ktor)
* [Ktor Slack chat](https://app.slack.com/client/T09229ZC6/C0A974TJ9). [Request an invite](https://surveys.jetbrains.com/s3/kotlin-slack-sign-up).

## Features

Here's a list of features included in this project:

| Name                                                                                         | Description                                                                        |
|----------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------|
| [CORS](https://start.ktor.io/p/io.ktor/server-cors)                                          | Enables Cross-Origin Resource Sharing (CORS)                                       |
| [AsyncAPI](https://start.ktor.io/p/com.asyncapi/server-asyncapi)                             | Generates and serves AsyncAPI documentation                                        |
| [Swagger](https://start.ktor.io/p/io.ktor/server-swagger)                                    | Serves Swagger UI for your project                                                 |
| [Authentication](https://start.ktor.io/p/io.ktor/server-auth)                                | Provides extension point for handling the Authorization header                     |
| [Authentication JWT](https://start.ktor.io/p/io.ktor/server-auth-jwt)                        | Handles JSON Web Token (JWT) bearer authentication scheme                          |
| [CSRF](https://start.ktor.io/p/io.ktor/server-csrf)                                          | Cross-site request forgery mitigation                                              |
| [Firebase authentication](https://start.ktor.io/p/com.kborowy/server-firebase-auth-provider) | Authentication provider for Firebase Auth module                                   |
| [Content Negotiation](https://start.ktor.io/p/io.ktor/server-content-negotiation)            | Provides automatic content conversion according to Content-Type and Accept headers |
| [kotlinx.serialization](https://start.ktor.io/p/io.ktor/server-kotlinx-serialization)        | Handles JSON serialization using kotlinx.serialization library                     |
| [Sessions](https://start.ktor.io/p/io.ktor/server-sessions)                                  | Adds support for persistent sessions through cookies or headers                    |
| [Resources](https://start.ktor.io/p/io.ktor/server-resources)                                | Provides type-safe routing                                                         |
| [Request Validation](https://start.ktor.io/p/io.ktor/server-request-validation)              | Adds validation for incoming requests                                              |
| [Call Logging](https://start.ktor.io/p/io.ktor/server-call-logging)                          | Logs client requests                                                               |
| [Koin](https://start.ktor.io/p/io.insert-koin/server-koin)                                   | Provides dependency injection                                                      |
| [PostgreSQL](https://start.ktor.io/p/org.jetbrains/server-postgres)                          | Adds Postgres database support                                                     |
| [WebSockets](https://start.ktor.io/p/io.ktor/server-websockets)                              | Adds WebSocket protocol support for bidirectional client connections               |

## Building & Running

To build or run the project, use one of the following tasks:

| Task             | Description       |
|------------------|-------------------|
| `./kotlin test`  | Run the tests     |
| `./kotlin build` | Build the project |
| `./kotlin run`   | Run the server    |

If the server starts successfully, you'll see the following output:

```
2024-12-04 14:32:45.584 [main] INFO  Application - Application started in 0.303 seconds.
2024-12-04 14:32:45.682 [main] INFO  Application - Responding at http://0.0.0.0:8080
```
