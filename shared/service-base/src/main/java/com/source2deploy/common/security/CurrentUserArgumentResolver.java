package com.source2deploy.common.security;

import com.source2deploy.common.exception.UnauthorizedException;
import com.source2deploy.common.i18n.CommonMessageCode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.MethodParameter;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

public class CurrentUserArgumentResolver implements HandlerMethodArgumentResolver {

    private final PrincipalResolver principalResolver;

    public CurrentUserArgumentResolver(PrincipalResolver principalResolver) {
        this.principalResolver = principalResolver;
    }

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        return parameter.hasParameterAnnotation(CurrentUser.class)
                && UserPrincipal.class.isAssignableFrom(parameter.getParameterType());
    }

    @Override
    public Object resolveArgument(MethodParameter parameter,
                                  ModelAndViewContainer mavContainer,
                                  NativeWebRequest webRequest,
                                  WebDataBinderFactory binderFactory) {
        HttpServletRequest request = webRequest.getNativeRequest(HttpServletRequest.class);
        UserPrincipal principal = principalResolver.resolve(request);
        CurrentUser annotation = parameter.getParameterAnnotation(CurrentUser.class);
        if (annotation != null && annotation.required() && !principal.authenticated()) {
            throw new UnauthorizedException(CommonMessageCode.UNAUTHORIZED);
        }
        return principal;
    }
}
