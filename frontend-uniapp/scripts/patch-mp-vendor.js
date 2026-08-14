const fs = require('fs')
const path = require('path')
const vendorPath = path.join(process.cwd(), 'dist/build/mp-weixin/common/vendor.js')
if (!fs.existsSync(vendorPath)) throw new Error(`Missing vendor bundle: ${vendorPath}`)
const source = fs.readFileSync(vendorPath, 'utf8')
const patched = source.replace(/if\(h\(wx\.preloadAssets\)\)/g, 'if(false&&h(wx.preloadAssets))')
if (source !== patched) {
  fs.writeFileSync(vendorPath, patched)
  console.log('Patched wx.preloadAssets in vendor bundle')
} else {
  console.log('No wx.preloadAssets call found in vendor bundle')
}
