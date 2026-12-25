package com.source2deploy.infrastructureservice.sandbox;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.Arrays;
import java.util.UUID;

/** Operator tool, deliberately separate from the worker. The source login needs SELECT only. */
public final class VaultImport {
    private VaultImport() {}

    public static void main(String[] args) {
        try {
            if (args.length != 6) throw VaultSecrets.denied();
            var ref = new VaultSecrets.Ref(UUID.fromString(args[1]),args[2],args[3],args[4],UUID.fromString(args[5]));
            var vault = new VaultSecrets(new ObjectMapper(),System.getenv("RELEASE_SANDBOX_VAULT_URL"),
                    System.getenv("RELEASE_SANDBOX_VAULT_READERS"));
            try (var connection = DriverManager.getConnection(System.getenv("LEGACY_DB_URL"),System.getenv("LEGACY_DB_USER"),
                    Files.readString(Path.of(System.getenv("LEGACY_DB_PASSWORD_FILE"))).stripTrailing())) {
                copy(connection,UUID.fromString(args[0]),ref,vault,Path.of(System.getenv("VAULT_IMPORT_TOKEN_FILE")));
            }
            System.out.println("s2d-secret://" + ref.version() + "/" + ref.key());
        } catch (Exception failure) {
            System.err.println("Secret import failed. Check source scope, version and Vault access.");
            System.exit(1);
        }
    }

    static void copy(Connection source, UUID rowId, VaultSecrets.Ref ref, VaultSecrets vault, Path writer) throws Exception {
        source.setReadOnly(true);
        try (var query = source.prepareStatement("""
                select convert_to(e.var_value,'UTF8') from deployment_env_vars e join deployments d on d.id=e.deployment_id
                where e.id=? and d.project_id=? and d.environment=? and e.var_key=?
                  and (d.service_key=? or d.release_group_id is null and d.service_key is null)
                """)) {
            query.setObject(1,rowId);
            query.setObject(2,ref.project());
            query.setString(3,ref.environment());
            query.setString(4,ref.key());
            query.setString(5,ref.service());
            try (var rows = query.executeQuery()) {
                if (!rows.next()) throw VaultSecrets.denied();
                var bytes = rows.getBytes(1);
                try {
                    vault.copyAndVerify(ref,bytes,writer);
                } finally {
                    Arrays.fill(bytes,(byte)0);
                }
            }
        }
    }
}
