package com.example.querylab.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

/**
 * Resets the per-request SQL counter, buffers the response body so headers remain
 * mutable after controller execution, and adds X-SQL-Query-Count to every response.
 */
@Component
public class QueryCountFilter extends OncePerRequestFilter {

    public static final String HEADER_NAME = "X-SQL-Query-Count";

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        QueryCountHolder.reset();
        ContentCachingResponseWrapper wrappedResponse = new ContentCachingResponseWrapper(response);
        try {
            filterChain.doFilter(request, wrappedResponse);
            wrappedResponse.setHeader(HEADER_NAME, String.valueOf(QueryCountHolder.get()));
            wrappedResponse.copyBodyToResponse();
        } finally {
            QueryCountHolder.clear();
        }
    }
}
