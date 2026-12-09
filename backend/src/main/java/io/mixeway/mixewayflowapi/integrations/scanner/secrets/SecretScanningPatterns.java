package io.mixeway.mixewayflowapi.integrations.scanner.secrets;

import java.util.List;

/**
 * Secret types the list endpoint leaves out unless {@code secret_type} names them.
 * Provider patterns come back from the call without that parameter. These are the generic
 * patterns and the AI-detected password pattern from GitHub's supported secret scanning patterns.
 */
public final class SecretScanningPatterns {

    public static final List<String> GENERIC_AND_AI = List.of(
            "ec_private_key",
            "generic_private_key",
            "http_basic_authentication_header",
            "http_bearer_authentication_header",
            "mongodb_connection_string",
            "mysql_connection_url",
            "openssh_private_key",
            "pgp_private_key",
            "postgres_connection_string",
            "rsa_private_key",
            "password"
    );

    private SecretScanningPatterns() {
    }
}
