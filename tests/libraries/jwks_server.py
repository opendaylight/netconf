#
# Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
#
# This program and the accompanying materials are made available under the
# terms of the Eclipse Public License v1.0 which accompanies this distribution,
# and is available at http://www.eclipse.org/legal/epl-v10.html
#

"""Small local HTTP server acting as a JWKS endpoint (RFC 7517).

Serves a fixed JWKS document on 127.0.0.1 at a random free port, so tests
can point a JWT-verifying service at a key they control instead of a real
identity provider.
"""

import contextlib
from http.server import BaseHTTPRequestHandler, HTTPServer
import json
import logging
import threading

log = logging.getLogger(__name__)


class _JWKSHandler(BaseHTTPRequestHandler):
    """Answers every GET with the JWKS document held by the server that
    received the request."""

    server: "_JwksHTTPServer"

    def do_GET(self):  # noqa: N802 (BaseHTTPRequestHandler's own naming)
        body = self.server.jwks_body
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, log_format, *args):
        log.debug("mock JWKS server: " + log_format, *args)


class _JwksHTTPServer(HTTPServer):
    """HTTP server on 127.0.0.1, at a random free port, holding the JWKS
    document its handlers serve."""

    def __init__(self, jwks_body: bytes):
        """Args:
        jwks_body (bytes): Encoded JWKS document to serve.
        """
        super().__init__(("127.0.0.1", 0), _JWKSHandler)
        self.jwks_body = jwks_body


@contextlib.contextmanager
def serve_jwks(jwks: dict):
    """Serves a fixed JWKS document for the duration of a with block, which
    receives the URL it is served at. The server is stopped when the block
    ends, also when it raises.

        with serve_jwks({"keys": [jwk]}) as jwks_url:
            ...

    The document cannot be changed while it is served; to serve different
    keys, enter another block.

    Args:
        jwks (dict): JWKS document to serve, e.g. {"keys": [...]}.

    Yields:
        str: URL the JWKS document is served at.
    """
    server = _JwksHTTPServer(json.dumps(jwks).encode())
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    url = f"http://127.0.0.1:{server.server_port}/jwks.json"
    log.info(f"Mock JWKS server serving {url}")
    try:
        yield url
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=5)
