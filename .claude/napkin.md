# Napkin Runbook

## Execution & Validation
1. **[2026-12-04] Keep protocol behavior aligned with the other Transport backends.**
   Do instead: check `transport-wd`, `transport-pm`, and `transport-pnx` before changing shared wire formats or README claims.

## Domain Behavior Guardrails
1. **[2026-12-04] Never commit or print the shared Waterdog key.**
   Do instead: keep the sample key empty and configure the live value only in the isolated server's local plugin config.
2. **[2026-12-04] Preserve Nukkit's own session and packet processing.**
   Do instead: route decoded batches through `Network.processBatch` and `Player.handleDataPacket`.
