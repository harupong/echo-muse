# Repository Guidelines

## Git / Fork Workflow

This repository is a personal fork of `https://github.com/nuitsjp/echo-muse`.

### Remotes
- `upstream`: `https://github.com/nuitsjp/echo-muse.git` (read-only; never push to `upstream`)
- `origin`: `https://github.com/harupong/echo-muse.git`

### Branches
- `main`: Exact mirror of `upstream/main`. Never commit fork-specific changes to `main`; update it only via fast-forward from `upstream/main`.
- `fork`: Primary branch for fork-specific changes. Perform fork development on `fork` (or topic branches based on `fork`).

### Commit Hygiene
- Keep `fork` history organized into logical, feature-level commits so rebasing onto `upstream/main` stays clean.
- When developing on a topic branch, squash work-in-progress commits into logical units before integrating into `fork`.
- For small fixes or adjustments to an existing fork commit, prefer `git commit --fixup <commit>` (with `rebase.autoSquash = true`) or amending/squashing into the target commit rather than accumulating scattered fix commits.
- Review `git log --oneline main..fork` and tidy up fragmented commits when finishing a feature or before syncing with `upstream`.

### Syncing with `upstream`
- Never alter `upstream`'s commit history and do not merge `upstream/main` into `fork`.
- Always update `main` to `upstream/main` and rebase `fork` on top of `upstream/main`:

```bash
git fetch upstream
git branch -f main upstream/main
git rebase upstream/main fork
git push origin main
git push --force-with-lease origin fork
```

### Submitting PRs to `upstream`
- Branch directly from `upstream/main` and `cherry-pick` only the intended commits, excluding fork-only files such as `AGENTS.md`.

## Related SDK Fork (`muse-gadget-android`)

Fork-specific call and BLE pairing changes live in a personal fork of `muse-gadget-android` rather than being vendored into `echo-muse`:

- `upstream`: `https://github.com/nuitsjp/muse-gadget-android.git` (read-only; never push or open PRs to `upstream`)
- `origin`: `https://github.com/harupong/muse-gadget-android.git`
- Local checkout (RodLaver): `/Users/haruo/dev/personal/harupong/muse-gadget-android`
- Distribution: Published via JitPack under `com.github.harupong.muse-gadget-android` using fork tags (e.g. `v0.1.0-fork.1`) referenced from `app/build.gradle.kts`.
- Sync workflow: Follow the same `main` / `fork` rebase workflow in `muse-gadget-android`, push a new `vX.Y.Z-fork.N` tag, then bump the tag in `echo-muse`.
