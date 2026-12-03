# CampusConnect

A web app where students and teachers find study partners, project teammates, clubs and research partners.
Written in plain Java (no framework, no libraries) with the JDK's built-in `HttpServer`. The page is plain HTML, CSS and JavaScript, and it can be installed on a phone as a PWA.

## Features

- **Post-based private team chat:** create a Project, Research post, Study Group, Club or Opportunity from Discover. Each post has its own chat inside that post card; only the owner and people who joined that specific post can read or send messages.
- **Smooth responsive UI:** animated page transitions, interactive buttons/cards, and a campus-photo background with a subtle blue overlay across the signed-in experience.
- **Accounts:** sign up and log in with a username and password.
- **Discover and People:** browse and create shared campus posts, students and teachers, with a **match %** from shared skills and interests.
- **Skill gap:** which skills a post needs that you don't have, and who has them.
- **Badges and XP**, and **CampusBot**, which answers questions like "Who knows Python?".
- **Saved data:** accounts, campus posts, memberships and post chat histories are saved to a JSON file and loaded on start.

## Run it on your computer

You need Java 17 or newer. On Windows, double-click `run.bat` to compile and start the app, or use the commands below in the VS Code terminal.

```
mkdir out
javac -d out -sourcepath src/main/java src/main/java/com/campusconnect/Main.java
java -cp out com.campusconnect.Main
```

Open http://localhost:8080 (only your computer can reach it). Add a port number at the end for another port, for example `... com.campusconnect.Main 9000`.

Run the tests:

```
javac -cp out -d out -sourcepath src/test/java src/test/java/com/campusconnect/Tests.java
java -cp out com.campusconnect.Tests
```

## Put it online (Docker)

```
docker build -t campusconnect .
docker run -p 8080:8080 -v campus-data:/app/data campusconnect
```

Any host that runs Docker works (Render, Railway, Fly.io). The host sets `PORT`, which switches the server to online mode.

| Setting | What it does |
|---|---|
| `PORT` | Set by the host. Its presence turns on online mode (listens on all addresses). |
| `DATA_FILE` | Where accounts and projects are saved. Default `data/campusconnect.json` (`/app/data/...` in Docker). |
| `ALLOWED_HOST` | Optional. Your domain (for example `campus.example.com`). Other `Host` headers are refused. |

**Keep the data between restarts:** mount a persistent disk or volume at `/app/data` (Fly.io volume, Render disk, `-v` with Docker). Free plans without a disk lose the file whenever the app restarts.

**HTTPS:** the host's proxy provides it. The server reads `X-Forwarded-Proto` to mark cookies `Secure` and send HSTS. It assumes exactly one proxy in front of it (true for Render, Railway and Fly.io).

## Project layout

```
src/main/java/com/campusconnect/
    Main.java        starts the server
    util/            Json, JsonSerializable, CampusException
    model/           Person, Student, Teacher, Post, PostType, ChatMessage, Request
    service/         Project, Accounts, CampusStore, CampusBot, SessionManager (the rules)
    web/             ApiHandler, StaticHandler, ProjectApi, Http, RateLimiter (HTTP layer)
src/test/java/   Tests.java (54 self-checking tests, no libraries)
web/             index.html, service worker, manifest, icons (served as-is)
docs/            REPORT.md (course report) and UML.md (class diagram)
```

## Security notes

- Passwords: PBKDF2-HMAC-SHA256 with a random salt. Eight wrong logins lock the account for ten minutes.
- Cookies: `HttpOnly`, `SameSite=Strict`, and `Secure` on HTTPS.
- The server checks `Host` and `Origin`, accepts only JSON for changes, and limits request size and JSON depth.
- Rate limits per IP address (all requests, changes, sign-ins) and per user (chat messages).
- The members-only chat rule is enforced on the server, not in the browser.
- Security headers: CSP, `X-Frame-Options`, `nosniff`, `Referrer-Policy`, HSTS on HTTPS.

## Known limits and next steps

- No password reset or email check yet; anyone can join an open project.
- The build uses plain `javac` (no Maven yet). Moving to Maven and JUnit 5 is the next cleanup.
- Data is one JSON file, saved every two seconds when something changes. A database (SQLite or PostgreSQL) is the next step for real use.
- Discover, People and Inbox are per-visitor demo data kept in memory (the 1000 most recent visitors).
- Not built yet: free-time matching, meetup-spot voting, Bangla language switch, notifications.


## Latest interface update

- Discover now contains the public Campus Community Chat for all signed-in users.
- The Chat navigation item is a Messenger-style inbox containing only posts the current user has joined.
- Opening an inbox item opens that post's existing member-only chat; the server still checks membership before returning or accepting messages.
- Activity totals and the Joined list now include joined Project/Research/Study Group posts from the Java project service.
- The profile-matching call-to-action appears only on Discover. After saving a profile, the app returns to Discover and the call-to-action disappears.
- Desktop layout uses a wide responsive canvas; phone layout switches to a compact single-column interface.

Run on Windows with `run.bat`, or compile and start `com.campusconnect.Main` from the project root as described below.
