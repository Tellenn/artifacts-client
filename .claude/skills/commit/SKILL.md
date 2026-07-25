# Commit Skill

Summarize staged changes, compile, then commit if the build passes.

## Steps

1. **Summarize staged changes**
   Run `git diff --staged` and describe what changed and why.

2. **Compile**
   - Bash: `./mvnw compile -q`
   - PowerShell: `.\mvnw.cmd compile -q`
   If compilation fails, report the errors and stop — do not commit.

3. **Propose a conventional commit message**
   Format: `<type>(<scope>): <description en français>`
   Types: `feat`, `fix`, `refactor`, `test`, `docs`, `chore`
   Wait for approval before committing.

4. **Commit**
   Use a heredoc to pass the message. Append:
   `Co-Authored-By: Claude Sonnet 4.6 <noreply@anthropic.com>`
