const fs = require('fs')
const path = require('path')

const root = process.cwd()
for (const dir of ['dist', 'unpackage']) {
  const target = path.join(root, dir)
  try {
    fs.rmSync(target, { recursive: true, force: true, maxRetries: 3, retryDelay: 200 })
  } catch (error) {
    if (error && (error.code === 'EBUSY' || error.code === 'EPERM')) {
      console.warn(`Skip locked path during clean: ${target}`)
      continue
    }
    throw error
  }
}
