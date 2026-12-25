package app.simplecloud.serverhost.runtime.rest.auth

enum class RestApiPermissionAction(val value: String) {
    READ("read"),
    WRITE("write"),
    DELETE("delete"),
}
