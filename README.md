# AI Wars

A Paper plugin for scheduled AI OG invasion events.

## Target platform
- Paper 1.21.11
- Java 21
- Maven

## Implemented in the current source
- Configurable 3-hour interval and 100-warrior roster.
- Ten configurable pre-war warnings, including the 1-hour warning.
- Admin commands: /ai off, /ai start, /ai status, /ai stop, /ai reload.
- Server-side combat NPCs with LT2 name tags, netherite equipment, enchanted sword and shield equipment.
- Configurable high-damage, high-health OG combat stats, movement speed, follow range and knockback resistance.
- Combat retaliation: warriors focus players who attack them, gain short combat boosts and nearby squadmates join the fight.
- Close-range strafing and spacing bursts to make sword fights less static.
- Consecutive-hit combo scaling with configurable bonus damage.
- Timed defensive windows that reduce incoming player damage while the shield is equipped.
- Five-warrior squads share a target and retarget together when their target goes offline or becomes unavailable.
- Player-targeted warriors withdraw when their assigned target is defeated.
- Warriors killed during the current war stay eliminated until the next invasion.
- Spawn batching to avoid creating the full roster in one server tick.
- Distance-based AI activity throttling: warriors outside the configured active radius pause mob AI until their target is close again.
- Configurable settings in config.yml.

## Important visual limitation
The current combatants are optimized server-side Zombie NPCs, not true player NPCs. Actual player skins/player-shaped models need a dedicated NPC/disguise integration and its compatible server-side dependency. The current source does not claim to provide player skins.

## Build
Run mvn -B clean package. The plugin JAR is created in target/.

The GitHub Actions workflow is manual-only; run it when you are ready to check the build.
