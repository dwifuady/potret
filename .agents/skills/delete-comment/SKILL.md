---
name: delete-comment
description: >-
  Audits, categorizes, and eliminates inline code comments across the repository,
  migrating non-obvious decisions to ADRs, filing issues for excuse workarounds,
  and tightening the comment ratchet lint baseline. Use when asked to delete
  comments, audit code comments, or tighten the comment ratchet.
---

# Delete Comment Workflow

Repeatably audit every code comment in the repository, take the right action for each category, and ratchet the comment ceiling down toward zero.

## Steps

1. **Scan all remaining comments and estimate lines shed:**
   Run [scan_comments.py](./scripts/scan_comments.py) from the repository root:
   ```powershell
   python .agents/skills/delete-comment/scripts/scan_comments.py
   ```
   Review every reported comment with its surrounding code context.

2. **Categorize every comment into one of four buckets:**
   - **Tautology:** Repeats what the code already makes clear.
   - **Stale:** References outdated names, counts, constants, or removed behavior.
   - **Excuse:** Justifies a hacky, brittle, or temporary workaround.
   - **Decision Record:** Documents an important, non-obvious architectural or hardware constraint.

3. **Execute the required action per category:**
   - **Tautology / Stale:** Delete the comment directly.
   - **Excuse:** Delete the comment and open a GitHub issue (`gh issue create`) describing the hacky workaround and proposed fix.
   - **Decision Record:** Move the rationale into a numbered ADR under `docs/adr/ADR-NNN-<slug>.md`, update `docs/adr/README.md`, and delete the inline comment.

4. **Tighten the ratchet baseline:**
   Run the Gradle ratchet updater so `config/comment-ratchet.json` locks in the new lower ceiling (never raise the ratchet on normal PRs):
   ```powershell
   .\gradlew.bat updateCommentRatchet
   ```

5. **Validate lint rule and build:**
   ```powershell
   .\gradlew.bat checkNoComments assembleDebug --console=plain
   ```
   Confirm `checkNoComments PASSED` and `BUILD SUCCESSFUL`.

6. **Report results:**
   Summarize counts by category (Tautology, Stale, Excuse, Decision Record), links to any new ADRs or Issues, exact lines of code shed, and the updated ratchet count (`maxTotalComments`).
