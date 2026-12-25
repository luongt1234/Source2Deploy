package com.source2deploy.deploymentservice.infrastructure.registry;

import com.source2deploy.deploymentservice.domain.model.ReleaseGroup;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BuildImageLookupIT {
    @Test void acceptsOnlyTheExpectedRepositoryAndDigestWithoutFollowingRedirects() throws Exception {
        var project = UUID.randomUUID();
        var group = mock(ReleaseGroup.class);
        when(group.id()).thenReturn(UUID.randomUUID());
        when(group.projectId()).thenReturn(project);
        when(group.commitHash()).thenReturn("a".repeat(40));
        when(group.manifestVersion()).thenReturn(1L);
        when(group.fetchCommandId()).thenReturn(UUID.randomUUID());
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var authority = "127.0.0.1:"+server.getAddress().getPort();
        var path = "images/"+project+"/api";
        var digest = "sha256:"+"c".repeat(64);
        var count = new AtomicInteger();
        var code = new AtomicInteger(200);
        var header = new AtomicReference<>(digest);
        server.createContext("/v2/"+path+"/manifests/"+digest, exchange -> {
            try (exchange) {
                count.incrementAndGet();
                if (header.get()!=null) exchange.getResponseHeaders().add("Docker-Content-Digest",header.get());
                if (code.get()==307) exchange.getResponseHeaders().add("Location","/redirect");
                exchange.sendResponseHeaders("HEAD".equals(exchange.getRequestMethod()) ? code.get() : 405,-1);
            }
        });
        server.createContext("/redirect", exchange -> {
            try (exchange) {
                count.incrementAndGet();
                exchange.sendResponseHeaders(200,-1);
            }
        });
        server.start();
        try {
            var lookup = new BuildImageLookup("http://"+authority,"images",project+"@"+group.commitHash());
            var child = new ReleaseGroup.Child(UUID.randomUUID(),"api","BUILD_SUCCEEDED",UUID.randomUUID(),
                    authority+"/"+path,digest,null,1,List.of());
            assertTrue(lookup.trusted(group));
            assertTrue(lookup.available(group,child));
            for (int status : List.of(401,404,429,503,307)) {
                code.set(status);
                assertFalse(lookup.available(group,child));
            }
            code.set(200);
            header.set(null);
            assertFalse(lookup.available(group,child));
            header.set("sha256:"+"d".repeat(64));
            assertFalse(lookup.available(group,child));
            var wrong = new BuildImageLookup("http://"+authority,"other","");
            assertFalse(wrong.trusted(group));
            assertFalse(wrong.available(group,child));
            assertEquals(8,count.get());
        } finally {
            server.stop(0);
        }
    }
}
