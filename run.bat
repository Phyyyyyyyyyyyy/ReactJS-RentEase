@echo off
rem Start RentEase for development: the API (Java, Spring Boot) on :8000 and the React dev server on :5173.
cd /d "%~dp0"
where java >nul 2>nul || (
  echo Java is not installed. Install Java 21 with: winget install EclipseAdoptium.Temurin.21.JDK
  goto :error
)
where node >nul 2>nul || (
  echo Node.js is not installed ^(needed for the React dev server^). Get version 22.13 or newer from https://nodejs.org/
  goto :error
)
if not exist "frontend\node_modules" (
  echo First-time setup: installing frontend packages...
  pushd frontend & call npm install & popd
)

rem With no database configured, the API starts its own PostgreSQL in backend-java\data.
rem Fill that one with the demo accounts and properties (never a database set in a .env file).
if not defined DATABASE_URL if not exist "backend-java\.env" if not exist ".env" set SEED_DEMO_DATA=true

echo Starting the API. The first start downloads Maven and the libraries it needs, which takes a few minutes.
start "RentEase API (Java)" cmd /k "cd backend-java && mvnw.cmd -q spring-boot:run"
start "RentEase web (React)" cmd /k "cd frontend && npm run dev"
echo Opening RentEase at http://localhost:5173/ ...
timeout /t 5 >nul
start "" http://localhost:5173/
exit /b 0

:error
pause
exit /b 1
