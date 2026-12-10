package com.skilledservices.platform.integration.mcp

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletRequestWrapper
import jakarta.servlet.http.HttpServletResponse
import org.springframework.security.web.savedrequest.HttpSessionRequestCache
import java.net.URLEncoder

/** Save only the OAuth hand-off, including clients that send its parameters as a form POST. */
internal class McpOAuthRequestCache : HttpSessionRequestCache() {
    init {
        setRequestMatcher { request -> request.requestURI == "/oauth2/authorize" &&
            request.method in setOf("GET", "POST") && request.getParameter("response_type") == "code" }
    }

    override fun saveRequest(request: HttpServletRequest, response: HttpServletResponse) {
        if (request.method != "POST" || request.requestURI != "/oauth2/authorize" || request.getParameter("response_type") != "code") {
            super.saveRequest(request, response); return
        }
        // Never replay the login POST or place its password/CSRF token in a redirect URL.
        val fields = listOf("client_id", "response_type", "redirect_uri", "scope", "state", "resource",
            "code_challenge", "code_challenge_method", "prompt", "response_mode", "nonce")
        val parameters = fields.mapNotNull { name -> request.getParameterValues(name)?.copyOf()?.let { name to it } }.toMap()
        val query = parameters.flatMap { (name, values) -> values.map { value ->
            URLEncoder.encode(name, Charsets.UTF_8) + "=" + URLEncoder.encode(value, Charsets.UTF_8)
        } }.joinToString("&")
        super.saveRequest(object : HttpServletRequestWrapper(request) {
            override fun getMethod() = "GET"
            override fun getQueryString() = query
            override fun getParameterMap(): Map<String, Array<String>> = parameters
        }, response)
    }
}
