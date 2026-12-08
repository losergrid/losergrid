/** Error thrown for any non-2xx API response. Mirrors Usergrid's `{error, error_description}` body. */
export class ApiError extends Error {
    /** HTTP status code (0 for network failures). */
    readonly status: number
    /** Usergrid error code, for example `expired_token`, `entity_not_found`. */
    readonly code: string

    constructor(status: number, code: string, message: string) {
        super(message)
        this.name = 'ApiError'
        this.status = status
        this.code = code
    }
}
