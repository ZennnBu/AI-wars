# AI Wars

A Paper plugin for scheduled AI OG invasion events.

## Target platform
- Paper 1.21.11
- Java 21
- Maven

## Current implementation
- Configurable invasion interval and AI count (defaults: 3 hours, 100 warriors).
- Ten configurable pre-war announcements, including the one-hour warning.
- /ai off, /ai start, /ai status, /ai stop, /ai reload.
- Warrior NPCs use server-side Minecraft mobs (not fake network-connected player accounts).
- Each warrior is assigned an online player target; if the target becomes unavailable, it chooses another.
- A warrior killed by a player is eliminated for that war.
- A warrior despawns after its assigned target dies.
- New invasion creates a fresh roster.

## Build
Run mvn -B package. The plugin JAR is created in target/.

The GitHub Actions workflow is manual-only so builds run when the repository owner chooses.
