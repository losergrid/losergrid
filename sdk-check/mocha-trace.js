'use strict'
// Optional mocha --require helper for run-sdk-tests.sh. With LG_TRACE=1 it prints every HTTP
// response with status >= 400 (method, URL, status, body) to stderr, so a failing SDK test can be
// matched to the request that went wrong. It does not change what the SDK sends.
if (process.env.LG_TRACE) {
    const requestPath = require.resolve('request', { paths: [process.cwd()] })
    const request = require(requestPath)
    const wrapped = function (uri, options, callback) {
        return request(uri, options, function (error, response) {
            if (error || (response && response.statusCode >= 400)) {
                const body = response && response.body ? String(response.body).slice(0, 300) : ''
                console.error('TRACE ' + options.method + ' ' + uri + ' -> ' + (response && response.statusCode) + ' ' + (error || '') + ' ' + body)
            }
            return callback.apply(this, arguments)
        })
    }
    Object.assign(wrapped, request)
    require.cache[requestPath].exports = wrapped
}
