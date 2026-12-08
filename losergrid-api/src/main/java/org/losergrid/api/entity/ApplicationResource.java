package org.losergrid.api.entity;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.smallrye.common.annotation.RunOnVirtualThread;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.util.List;
import java.util.Locale;
import org.losergrid.api.auth.Access;
import org.losergrid.api.config.CqlStorage;
import org.losergrid.core.api.UsergridResponse;
import org.losergrid.core.exception.NotFoundException;
import org.losergrid.core.model.Application;
import org.losergrid.core.model.CollectionNames;
import org.losergrid.storage.cql.EntityRepository;

/**
 * {@code GET /{org}/{app}}: application metadata with its collections and entity counts,
 * in Usergrid's shape.
 */
@Path("/{org}/{app}")
@Produces(MediaType.APPLICATION_JSON)
@Access(Access.Level.APP_DATA)
@RunOnVirtualThread
public class ApplicationResource {

    /** Counting stops at this many entities per collection; the collection is then flagged. */
    static final int COUNT_CAP = 10_000;

    private final CqlStorage storage;
    private final ObjectMapper mapper;

    @Inject
    public ApplicationResource(CqlStorage storage, ObjectMapper mapper) {
        this.storage = storage;
        this.mapper = mapper;
    }

    @GET
    public UsergridResponse get(@PathParam("org") String orgName, @PathParam("app") String appName) {
        long started = System.currentTimeMillis();
        Application app = storage.tenants().findApplication(orgName, appName)
                .orElseThrow(() -> new NotFoundException("application_not_found",
                        "Application '" + orgName + "/" + appName + "' not found"));

        ObjectNode collections = mapper.createObjectNode();
        List<String> names = storage.entities().listCollections(app.id()).stream().sorted().toList();
        for (String name : names) {
            EntityRepository.MemberCount count = storage.entities().countMembers(app.id(), name, COUNT_CAP);
            ObjectNode c = collections.putObject(name);
            c.put("name", name);
            c.put("title", name.substring(0, 1).toUpperCase(Locale.ROOT) + name.substring(1));
            c.put("type", CollectionNames.singularize(name));
            c.put("count", count.count());
            if (count.capped()) {
                c.put("countCapped", true);
            }
        }

        ObjectNode entity = mapper.createObjectNode();
        entity.put("uuid", app.id().toString());
        entity.put("type", "application");
        entity.put("name", app.orgName() + "/" + app.name());
        entity.put("created", app.createdAt().toEpochMilli());
        entity.putObject("metadata").set("collections", collections);

        return UsergridResponse.of("get", app.id().toString(), null, "/", List.of(entity), null, started);
    }
}
