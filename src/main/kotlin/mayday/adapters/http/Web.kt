package mayday.adapters.http

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import mayday.MaydayProperties
import org.springframework.context.annotation.Configuration
import org.springframework.core.io.ClassPathResource
import org.springframework.core.io.FileSystemResource
import org.springframework.core.io.Resource
import org.springframework.http.CacheControl
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** Serves the built web interface from MAYDAY_WEB_DIR or the classpath. Hashed assets are immutable. */
@Configuration(proxyBeanMethods = false)
class StaticFiles(private val props: MaydayProperties) : WebMvcConfigurer {
    val root: String = props.webDir.takeIf { it.isNotBlank() }?.let { "file:" + Path.of(it).toAbsolutePath().normalize() + "/" } ?: "classpath:/static/"

    fun index(): Resource = props.webDir.takeIf { it.isNotBlank() }?.let { FileSystemResource(Path.of(it).resolve("index.html")) } ?: ClassPathResource("static/index.html")

    override fun addResourceHandlers(registry: ResourceHandlerRegistry) {
        registry.addResourceHandler("/assets/**").addResourceLocations(root + "assets/")
            .setCacheControl(CacheControl.maxAge(365, TimeUnit.DAYS).cachePublic().immutable())
        registry.addResourceHandler("/**").addResourceLocations(root).setCacheControl(CacheControl.noCache())
    }
}

/** The single-page-app fallback: unknown GET paths without a file extension get index.html. */
@Component
class WebFilters(private val static: StaticFiles) : OncePerRequestFilter() {
    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        val path = request.requestURI.removePrefix(request.contextPath)
        val get = request.method == "GET" || request.method == "HEAD"
        if (!get || API_PATHS.any { path.startsWith(it) } || path == "/index.html" || path.substringAfterLast('/').contains('.')) return chain.doFilter(request, response)
        if (!static.index().exists()) {
            response.contentType = MediaType.TEXT_HTML_VALUE
            response.writer.write(PLACEHOLDER)
            return
        }
        request.getRequestDispatcher("/index.html").forward(request, response)
    }

    companion object {
        /** Paths of the HTTP API, probes and metrics. Everything else belongs to the web interface. */
        val API_PATHS = listOf("/api/", "/mcp", "/scim/", "/telemetry/", "/healthz", "/livez", "/readyz", "/metrics")
        const val PLACEHOLDER = "<!doctype html><title>Mayday</title><p style='font-family:monospace'>The web interface is not built. Run <code>make web</code>.</p>"
    }
}
