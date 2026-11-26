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


class JwksServer:
    """A small local HTTP server serving a fixed JWKS document.

    The document cannot be changed once the server is created; to serve
    different keys, start another server.

    Can be used as a context manager, which starts the server on entry,
    yields the URL the document is served at and stops the server on exit:

        with JwksServer({"keys": [jwk]}) as jwks_url:
            ...
    """

    def __init__(self, jwks: dict):
        """Args:
        jwks (dict): JWKS document to serve, e.g. {"keys": [...]}.
        """
        self._server = _JwksHTTPServer(json.dumps(jwks).encode())
        self._thread = threading.Thread(target=self._server.serve_forever, daemon=True)

    def start(self) -> str:
        """Starts the server in the background.

        Returns:
            str: URL the JWKS document is served at.
        """
        self._thread.start()
        port = self._server.server_port
        url = f"http://127.0.0.1:{port}/jwks.json"
        log.info(f"Mock JWKS server serving {url}")
        return url

    def stop(self):
        """Stops the server."""
        self._server.shutdown()
        self._server.server_close()
        self._thread.join(timeout=5)

    def __enter__(self) -> str:
        """Starts the server.

        Returns:
            str: URL the JWKS document is served at.
        """
        return self.start()

    def __exit__(self, exc_type, exc_value, traceback):
        """Stops the server, also when the block raised. Does not suppress
        the exception."""
        self.stop()
