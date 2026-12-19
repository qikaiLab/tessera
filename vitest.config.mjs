import { configDefaults, defineConfig } from 'vitest/config'

export default defineConfig({
  test: {
    // Playwright owns tests/e2e; sync-server uses node --test; android uses Gradle JUnit.
    exclude: [...configDefaults.exclude, 'tests/e2e/**', 'sync-server/tests/**', 'android/**']
  }
})
