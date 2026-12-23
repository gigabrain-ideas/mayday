package mayday.organization.application.scim

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import mayday.MaydayProperties
import mayday.organization.domain.model.DirectoryGroup
import mayday.organization.domain.model.GroupEdit
import mayday.organization.domain.model.GroupFilter
import mayday.organization.domain.model.Principal
import mayday.organization.domain.model.ProvisionedUser
import mayday.organization.domain.model.User
import mayday.organization.domain.model.UserFilter
import mayday.organization.domain.primary.Provisioning
import mayday.shared.domain.model.DomainException
import mayday.shared.domain.model.Ids
import mayday.shared.domain.model.Invalid
import mayday.shared.domain.model.Unauthenticated
import mayday.shared.infrastructure.json.JSON
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

private const val USER = "urn:ietf:params:scim:schemas:core:2.0:User"
private const val GROUP = "urn:ietf:params:scim:schemas:core:2.0:Group"
private const val LIST = "urn:ietf:params:scim:api:messages:2.0:ListResponse"
private const val ERROR = "urn:ietf:params:scim:api:messages:2.0:Error"
private val SCIM_JSON = MediaType.parseMediaType("application/scim+json")

/** A request that SCIM answers with its own [scimType], for example "invalidFilter" or "noTarget". */
private class ScimError(
    val scimType: String,
    message: String,
) : DomainException("invalid", message)

private val FILTER = Regex("""^\s*([A-Za-z.]+)\s+eq\s+"((?:[^"\\]|\\.)*)"\s*$""", RegexOption.IGNORE_CASE)
private val MEMBER_PATH = Regex("""^members\[\s*value\s+eq\s+"([^"]+)"\s*]$""", RegexOption.IGNORE_CASE)

/**
 * SCIM 2.0 service provider (RFC 7643, RFC 7644) for Users and Groups. Any SCIM client works: Microsoft Entra ID, Okta, OneLogin,
 * JumpCloud, Keycloak plugins. Only a bearer token with the SCIM scope of an administrator has access.
 */
@RestController
@RequestMapping("/scim/v2")
class ScimEndpoints(
    private val svc: Provisioning,
    props: MaydayProperties,
) {
    private val base = props.baseUrl + "/scim/v2"

    // ---- discovery ----

    @GetMapping("/ServiceProviderConfig")
    suspend fun config(
        @AuthenticationPrincipal a: Principal,
    ) = scim(a) { _ ->
        ok(
            buildJsonObject {
                putJsonArray("schemas") { add(JsonPrimitive("urn:ietf:params:scim:schemas:core:2.0:ServiceProviderConfig")) }
                putJsonObject("patch") { put("supported", true) }
                putJsonObject("bulk") {
                    put("supported", false)
                    put("maxOperations", 0)
                    put("maxPayloadSize", 0)
                }
                putJsonObject("filter") {
                    put("supported", true)
                    put("maxResults", 500)
                }
                putJsonObject("changePassword") { put("supported", false) }
                putJsonObject("sort") { put("supported", false) }
                putJsonObject("etag") { put("supported", false) }
                putJsonArray("authenticationSchemes") {
                    add(
                        buildJsonObject {
                            put("type", "oauthbearertoken")
                            put("name", "Bearer token")
                            put("description", "An access token with the SCIM scope")
                        },
                    )
                }
            },
        )
    }

    @GetMapping("/ResourceTypes")
    suspend fun resourceTypes(
        @AuthenticationPrincipal a: Principal,
    ) = scim(a) { _ ->
        val types =
            listOf(Triple("User", "/Users", USER), Triple("Group", "/Groups", GROUP)).map { (name, ep, schema) ->
                buildJsonObject {
                    putJsonArray("schemas") { add(JsonPrimitive("urn:ietf:params:scim:schemas:core:2.0:ResourceType")) }
                    put("id", name)
                    put("name", name)
                    put("endpoint", ep)
                    put("schema", schema)
                }
            }
        ok(list(types, types.size.toLong(), 1))
    }

    @GetMapping("/Schemas")
    suspend fun schemas(
        @AuthenticationPrincipal a: Principal,
    ) = scim(a) { _ ->
        val items =
            listOf(USER to "User", GROUP to "Group").map { (id, name) ->
                buildJsonObject {
                    put("id", id)
                    put("name", name)
                }
            }
        ok(list(items, items.size.toLong(), 1))
    }

    // ---- users ----

    @GetMapping("/Users")
    suspend fun users(
        @AuthenticationPrincipal a: Principal,
        @RequestParam(required = false) filter: String?,
        @RequestParam(required = false) startIndex: Int?,
        @RequestParam(required = false) count: Int?,
    ) = scim(a) { p ->
        val start = (startIndex ?: 1).coerceAtLeast(1)
        val r = svc.users(userFilter(filter), start, (count ?: 100).coerceIn(0, 500))
        ok(list(r.items.map(::user), r.total ?: r.items.size.toLong(), start))
    }

    @GetMapping("/Users/{id}")
    suspend fun getUser(
        @AuthenticationPrincipal a: Principal,
        @PathVariable id: String,
    ) = scim(a) { p -> ok(user(svc.user(Ids.of(id, "user id")))) }

    @PostMapping("/Users")
    suspend fun createUser(
        @AuthenticationPrincipal a: Principal,
        @RequestBody(required = false) body: String?,
    ) = scim(a) { p -> ok(user(svc.createUser(provisioned(body(body)))), HttpStatus.CREATED) }

    @PutMapping("/Users/{id}")
    suspend fun replaceUser(
        @AuthenticationPrincipal a: Principal,
        @PathVariable id: String,
        @RequestBody(required = false) body: String?,
    ) = scim(a) { p -> ok(user(svc.updateUser(Ids.of(id, "user id"), provisioned(body(body))))) }

    @PatchMapping("/Users/{id}")
    suspend fun patchUser(
        @AuthenticationPrincipal a: Principal,
        @PathVariable id: String,
        @RequestBody(required = false) body: String?,
    ) = scim(a) { p ->
        val u = svc.user(Ids.of(id, "user id"))
        val doc = user(u).toMutableMap()
        val ops = operations(body(body))
        val named = ops.any(::setsDisplayName)
        for (op in ops) applyUserOp(doc, op, named)
        ok(user(svc.updateUser(u.id, provisioned(JsonObject(doc), activeByDefault = !u.disabled))))
    }

    @DeleteMapping("/Users/{id}")
    suspend fun deleteUser(
        @AuthenticationPrincipal a: Principal,
        @PathVariable id: String,
    ) = scim(a) { p ->
        svc.deleteUser(Ids.of(id, "user id"))
        ResponseEntity.noContent().build<String>()
    }

    // ---- groups ----

    @GetMapping("/Groups")
    suspend fun groups(
        @AuthenticationPrincipal a: Principal,
        @RequestParam(required = false) filter: String?,
        @RequestParam(required = false) startIndex: Int?,
        @RequestParam(required = false) count: Int?,
        @RequestParam(required = false) excludedAttributes: String?,
    ) = scim(a) { p ->
        val start = (startIndex ?: 1).coerceAtLeast(1)
        val r = svc.groups(groupFilter(filter), start, (count ?: 100).coerceIn(0, 500))
        ok(list(r.items.map { group(it, withMembers(excludedAttributes)) }, r.total ?: r.items.size.toLong(), start))
    }

    @GetMapping("/Groups/{id}")
    suspend fun getGroup(
        @AuthenticationPrincipal a: Principal,
        @PathVariable id: String,
        @RequestParam(required = false) excludedAttributes: String?,
    ) = scim(a) { p -> ok(group(svc.group(Ids.of(id, "group id")), withMembers(excludedAttributes))) }

    @PostMapping("/Groups")
    suspend fun createGroup(
        @AuthenticationPrincipal a: Principal,
        @RequestBody(required = false) body: String?,
    ) = scim(a) { p ->
        val b = body(body)
        ok(
            group(svc.createGroup(b.str("displayName").orEmpty(), b.str("externalId"), memberIds(b["members"])), true),
            HttpStatus.CREATED,
        )
    }

    @PutMapping("/Groups/{id}")
    suspend fun replaceGroup(
        @AuthenticationPrincipal a: Principal,
        @PathVariable id: String,
        @RequestBody(required = false) body: String?,
    ) = scim(a) { p ->
        val b = body(body)
        val edits =
            listOf(
                GroupEdit.Rename(b.str("displayName").orEmpty()),
                GroupEdit.SetExternalId(b.str("externalId")),
                GroupEdit.ReplaceMembers(memberIds(b["members"])),
            )
        ok(group(svc.changeGroup(Ids.of(id, "group id"), edits), true))
    }

    @PatchMapping("/Groups/{id}")
    suspend fun patchGroup(
        @AuthenticationPrincipal a: Principal,
        @PathVariable id: String,
        @RequestBody(required = false) body: String?,
    ) = scim(a) { p ->
        ok(group(svc.changeGroup(Ids.of(id, "group id"), operations(body(body)).flatMap(::groupEdits)), true))
    }

    @DeleteMapping("/Groups/{id}")
    suspend fun deleteGroup(
        @AuthenticationPrincipal a: Principal,
        @PathVariable id: String,
    ) = scim(a) { p ->
        svc.deleteGroup(Ids.of(id, "group id"))
        ResponseEntity.noContent().build<String>()
    }

    // ---- mapping ----

    private fun user(u: User) =
        buildJsonObject {
            putJsonArray("schemas") { add(JsonPrimitive(USER)) }
            put("id", u.id.toString())
            u.scimExternalId?.let { put("externalId", it) }
            put("userName", u.email)
            putJsonObject("name") { put("formatted", u.name) }
            put("displayName", u.name)
            putJsonArray("emails") {
                add(
                    buildJsonObject {
                        put("value", u.email)
                        put("type", "work")
                        put("primary", true)
                    },
                )
            }
            put("active", !u.disabled)
            putJsonObject("meta") {
                put("resourceType", "User")
                put("created", u.createdAt.toString())
                put("location", "$base/Users/${u.id}")
            }
        }

    private suspend fun group(
        g: DirectoryGroup,
        withMembers: Boolean,
    ): JsonObject {
        val members = if (withMembers) svc.members(g) else null
        return group(g, members)
    }

    private fun group(
        g: DirectoryGroup,
        members: List<User>?,
    ) = buildJsonObject {
        putJsonArray("schemas") { add(JsonPrimitive(GROUP)) }
        put("id", g.id.toString())
        g.externalId?.let { put("externalId", it) }
        put("displayName", g.displayName)
        if (members != null) {
            putJsonArray("members") {
                members.forEach { u ->
                    add(
                        buildJsonObject {
                            put("value", u.id.toString())
                            put("display", u.name)
                            put("\$ref", "$base/Users/${u.id}")
                        },
                    )
                }
            }
        }
        putJsonObject("meta") {
            put("resourceType", "Group")
            put("created", g.createdAt.toString())
            put("lastModified", g.updatedAt.toString())
            put("location", "$base/Groups/${g.id}")
        }
    }

    private fun provisioned(
        b: JsonObject,
        activeByDefault: Boolean = true,
    ): ProvisionedUser {
        val emails = (b["emails"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        val primary = (emails.firstOrNull { it["primary"].bool() == true } ?: emails.firstOrNull())?.str("value")
        val n = b["name"] as? JsonObject
        val name = b.str("displayName") ?: n?.str("formatted") ?: listOfNotNull(n?.str("givenName"), n?.str("familyName")).joinToString(" ")
        return ProvisionedUser(b.str("userName").orEmpty(), name, b["active"].bool() ?: activeByDefault, b.str("externalId"), primary)
    }

    /** Paths that Mayday does not store are ignored. */
    private fun groupEdits(op: JsonObject): List<GroupEdit> {
        val kind = kind(op)
        val path = op.str("path")?.trim()
        val value = op["value"]
        if (path == null) {
            val attributes = attributes(kind, value)
            return listOfNotNull(
                scalar(attributes["displayName"])?.let(GroupEdit::Rename),
                if ("externalId" in attributes) GroupEdit.SetExternalId(scalar(attributes["externalId"])) else null,
                attributes["members"]?.let {
                    if (kind == "add") GroupEdit.AddMembers(memberIds(it)) else GroupEdit.ReplaceMembers(memberIds(it))
                },
            )
        }
        val member = MEMBER_PATH.matchEntire(path)?.groupValues?.get(1)
        val edit =
            when {
                member != null && kind == "remove" -> GroupEdit.RemoveMembers(setOf(Ids.of(member, "member id")))
                path.equals("members", true) -> memberEdit(kind, value)
                path.equals("displayName", true) && kind != "remove" -> scalar(value)?.let(GroupEdit::Rename)
                path.equals("externalId", true) -> GroupEdit.SetExternalId(if (kind == "remove") null else scalar(value))
                else -> null
            }
        return listOfNotNull(edit)
    }

    private fun memberEdit(
        kind: String,
        value: JsonElement?,
    ): GroupEdit =
        when {
            kind == "remove" && (value == null || value is JsonNull) -> GroupEdit.ReplaceMembers(emptySet())
            value == null -> throw Invalid("The operation '$kind' on members needs a value")
            kind == "remove" -> GroupEdit.RemoveMembers(memberIds(value))
            kind == "add" -> GroupEdit.AddMembers(memberIds(value))
            else -> GroupEdit.ReplaceMembers(memberIds(value))
        }

    /** Applies one PATCH operation to the SCIM document of a user. Paths that Mayday does not store (for example enterprise extensions) are ignored. */
    private fun applyUserOp(
        doc: MutableMap<String, JsonElement>,
        op: JsonObject,
        named: Boolean,
    ) {
        val kind = kind(op)
        val path = op.str("path")?.trim()
        val value = op["value"] ?: JsonNull
        if (path == null) {
            attributes(kind, value).forEach { (k, v) -> if (k.contains('.')) setPath(doc, k, v, named) else doc[k] = v }
            return
        }
        if (path.lowercase().startsWith("emails")) {
            val v =
                if (path.contains(']')) {
                    value.text()
                } else {
                    (value as? JsonArray)?.firstOrNull()?.let { (it as? JsonObject)?.str("value") }
                        ?: value.text()
                }
            if (kind != "remove" &&
                v != null
            ) {
                doc["emails"] =
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("value", v)
                                put("primary", true)
                            },
                        )
                    }
            }
            return
        }
        if (kind == "remove") doc.remove(path) else setPath(doc, path, value, named)
    }

    private fun setsDisplayName(op: JsonObject): Boolean {
        val path = op.str("path")?.trim()
        return when {
            kind(op) == "remove" -> false
            path == null -> (op["value"] as? JsonObject)?.str("displayName") != null
            else -> path.equals("displayName", true) && op.str("value") != null
        }
    }

    /** New name parts give the name, except when the request also sets the display name ([named]). */
    private fun setPath(
        doc: MutableMap<String, JsonElement>,
        path: String,
        value: JsonElement,
        named: Boolean,
    ) {
        val parts = path.split('.')
        val key = doc.keys.firstOrNull { it.equals(parts[0], true) } ?: parts[0]
        if (parts.size == 1) {
            doc[key] = value
            return
        }
        val inner = (doc[key] as? JsonObject)?.toMutableMap() ?: mutableMapOf()
        val sub = inner.keys.firstOrNull { it.equals(parts[1], true) } ?: parts[1]
        inner[sub] = value
        if (key == "name") {
            inner.remove("formatted")
            if (!named) doc.remove("displayName")
        }
        doc[key] = JsonObject(inner)
    }

    // ---- helpers ----

    private fun list(
        items: List<JsonElement>,
        total: Long,
        start: Int,
    ) = buildJsonObject {
        putJsonArray("schemas") { add(JsonPrimitive(LIST)) }
        put("totalResults", total)
        put("startIndex", start)
        put("itemsPerPage", items.size)
        put("Resources", JsonArray(items))
    }

    private fun userFilter(raw: String?): UserFilter? {
        val (attribute, value) = filter(raw) ?: return null
        return when (attribute.lowercase()) {
            "username", "emails", "emails.value" -> UserFilter.ByEmail(value)
            "externalid" -> UserFilter.ByExternalId(value)
            "id" -> UserFilter.ById(Ids.of(value, "user id"))
            else -> throw unsupportedFilter(attribute)
        }
    }

    private fun groupFilter(raw: String?): GroupFilter? {
        val (attribute, value) = filter(raw) ?: return null
        return when (attribute.lowercase()) {
            "displayname" -> GroupFilter.ByDisplayName(value)
            "externalid" -> GroupFilter.ByExternalId(value)
            "id" -> GroupFilter.ById(Ids.of(value, "group id"))
            else -> throw unsupportedFilter(attribute)
        }
    }

    private fun filter(raw: String?): Pair<String, String>? {
        if (raw.isNullOrBlank()) return null
        val m =
            FILTER.matchEntire(raw)
                ?: throw ScimError("invalidFilter", "Only filters of the form 'attribute eq \"value\"' are supported")
        return m.groupValues[1] to m.groupValues[2].replace("\\\"", "\"").replace("\\\\", "\\")
    }

    private fun unsupportedFilter(attribute: String) = ScimError("invalidFilter", "Filtering by '$attribute' is not supported")

    private fun withMembers(excluded: String?) = excluded?.split(',')?.none { it.trim().equals("members", true) } ?: true

    private fun memberIds(v: JsonElement?): Set<UUID> =
        when (v) {
            null, is JsonNull -> emptyList()
            is JsonArray -> v
            else -> listOf(v)
        }.map { Ids.of((it as? JsonObject)?.str("value") ?: throw Invalid("Each member needs a 'value'"), "member id") }.toSet()

    private fun kind(op: JsonObject): String {
        val kind = op.str("op")?.lowercase() ?: throw Invalid("Each operation needs 'op'")
        if (kind !in setOf("add", "replace", "remove")) throw Invalid("Unknown operation '$kind'")
        return kind
    }

    /** The attributes of an operation with no path (RFC 7644, section 3.5.2). */
    private fun attributes(
        kind: String,
        value: JsonElement?,
    ): JsonObject {
        if (kind == "remove") throw ScimError("noTarget", "The operation 'remove' needs a path")
        return value as? JsonObject ?: throw Invalid("An operation with no path needs an object as its value")
    }

    private fun scalar(v: JsonElement?): String? {
        if (v != null && v !is JsonPrimitive) throw Invalid("A single value is required")
        return v.text()
    }

    private fun operations(b: JsonObject): List<JsonObject> =
        (b["Operations"] ?: b["operations"])?.jsonArray?.map { it.jsonObject } ?: throw Invalid("'Operations' is required")

    private fun body(raw: String?): JsonObject {
        if (raw.isNullOrBlank()) throw Invalid("A JSON body is required")
        return runCatching { JSON.parseToJsonElement(raw).jsonObject }.getOrElse { throw Invalid("The body is not a JSON object") }
    }

    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

    private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

    /** Entra sends booleans as the strings "True" and "False". */
    private fun JsonElement?.bool(): Boolean? =
        (this as? JsonPrimitive)?.let {
            it.booleanOrNull
                ?: it.content.lowercase().toBooleanStrictOrNull()
        }

    private fun ok(
        body: JsonElement,
        status: HttpStatus = HttpStatus.OK,
    ): ResponseEntity<String> =
        ResponseEntity.status(status).contentType(SCIM_JSON).body(JSON.encodeToString(JsonElement.serializer(), body))

    private suspend fun scim(
        principal: Principal,
        block: suspend (Principal) -> ResponseEntity<String>,
    ): ResponseEntity<String> =
        try {
            svc.requireScim()
            block(principal)
        } catch (e: DomainException) {
            val (status, type) =
                when {
                    e is ScimError -> HttpStatus.BAD_REQUEST to e.scimType
                    e.code == "not_found" -> HttpStatus.NOT_FOUND to null
                    e.code == "conflict" -> HttpStatus.CONFLICT to "uniqueness"
                    e.code == "unauthenticated" -> HttpStatus.UNAUTHORIZED to null
                    e.code == "forbidden" -> HttpStatus.FORBIDDEN to null
                    else -> HttpStatus.BAD_REQUEST to "invalidValue"
                }
            ok(
                buildJsonObject {
                    putJsonArray("schemas") { add(JsonPrimitive(ERROR)) }
                    put("status", status.value().toString())
                    type?.let { put("scimType", it) }
                    put("detail", e.message ?: e.code)
                },
                status,
            )
        }
}
