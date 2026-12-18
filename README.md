# Craterfall — Destructible Terrain Artillery

Real-time multiplayer and single-player 2D destructible-terrain artillery game built with React + Vite + Canvas on the frontend and Java 21 + Spring Boot 3 + Spring WebSocket on the backend.

## Architecture

- **Root (`pom.xml`)**: Multi-module Maven build orchestrating `frontend` and `backend`.
- **`frontend/`**: Existing React 19 + TypeScript + Tailwind CSS + HTML5 Canvas client built via `frontend-maven-plugin` (`vite build`).
- **`backend/`**: Java 21 + Spring Boot 3 + Spring WebSocket authoritative game server with in-memory session, room, physics, destructible terrain, and AI management (no database or authentication required).

All HTTP traffic (static frontend assets, `/api/*` REST endpoints) and WebSocket traffic (`/ws`) are served through a single port: **8084**.

## Build & Run

### Single Maven Build

```bash
mvn clean package
java -jar backend/target/craterfall.jar
```

### Docker Compose

```bash
docker compose up --build
```

Then open `http://localhost:8084`.
