package org.losergrid.api.error;

import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.jboss.resteasy.reactive.server.ServerExceptionMapper;
import org.losergrid.core.api.ErrorResponse;
import org.losergrid.core.exception.LoserGridException;
import org.losergrid.core.exception.TooManyRequestsException;

public class ApiExceptionMapper {

    @ServerExceptionMapper
    public Response mapLoserGrid(LoserGridException e) {
        Response.ResponseBuilder rb = Response.status(e.statusCode())
                .type(MediaType.APPLICATION_JSON_TYPE)
                .entity(ErrorResponse.of(e.errorCode(), e.getMessage()));
        if (e.statusCode() == 401 && !"invalid_client".equals(e.errorCode())) {
            rb.header(HttpHeaders.WWW_AUTHENTICATE,
                    "unauthorized".equals(e.errorCode()) ? "Bearer" : "Bearer error=\"invalid_token\"");
        }
        if (e instanceof TooManyRequestsException tooMany) {
            rb.header(HttpHeaders.RETRY_AFTER, tooMany.retryAfterSeconds());
        }
        return rb.build();
    }

    @ServerExceptionMapper
    public Response mapIllegalArgument(IllegalArgumentException e) {
        return Response.status(Response.Status.BAD_REQUEST)
                .type(MediaType.APPLICATION_JSON_TYPE)
                .entity(ErrorResponse.of("invalid_request", e.getMessage()))
                .build();
    }
}
