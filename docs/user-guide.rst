.. _netconf-user-guide:

.. |ss| raw:: html

   <strike>

.. |se| raw:: html

   </strike>

NETCONF User Guide
==================

Overview
--------

NETCONF is an XML-based protocol used for configuration and monitoring
devices in the network. The base NETCONF protocol is described in
`RFC-6241 <https://www.rfc-editor.org/rfc/rfc6241>`__.

**NETCONF in OpenDaylight:.**

OpenDaylight supports the NETCONF protocol as a northbound server as
well as a southbound plugin. It also includes a set of test tools for
simulating NETCONF devices and clients.

Southbound (netconf-connector)
------------------------------

The NETCONF southbound plugin is capable of connecting to remote NETCONF
devices and exposing their configuration/operational datastores, RPCs
and notifications as MD-SAL mount points. These mount points allow
applications and remote users (over RESTCONF) to interact with the
mounted devices.

In terms of RFCs, the connector supports:

-  `RFC-6241 <https://www.rfc-editor.org/rfc/rfc6241>`__

-  `RFC-5277 <https://www.rfc-editor.org/rfc/rfc5277>`__

-  `RFC-6022 <https://www.rfc-editor.org/rfc/rfc6022>`__

-  `RFC-7895 <https://www.rfc-editor.org/rfc/rfc7895>`__

**Netconf-connector is fully model-driven (utilizing the YANG modeling
language) so in addition to the above RFCs, it supports any
data/RPC/notifications described by a YANG model that is implemented by
the device.**

.. tip::

    NETCONF southbound can be activated by installing
    ``odl-netconf-connector-all`` Karaf feature.

RESTCONF feature layout
~~~~~~~~~~~~~~~~~~~~~~~

RESTCONF northbound features are split by HTTP implementation:

.. list-table::
   :header-rows: 1
   :widths: 2 5

   * - Karaf feature
     - Purpose
   * - ``odl-restconf-nb``
     - Current RESTCONF northbound based on the Netty HTTP endpoint. This is the recommended feature for
       RESTCONF deployments.
   * - ``odl-restconf-openapi``
     - OpenAPI support for the Netty-based RESTCONF northbound. Installing it also installs
       ``odl-restconf-nb``.
   * - ``odl-restconf-nb-jaxrs``
     - Deprecated JAX-RS-based RESTCONF northbound, retained for compatibility with deployments that still
       depend on the legacy Jetty/JAX-RS endpoint.
   * - ``odl-restconf-openapi-jaxrs``
     - OpenAPI support for the deprecated JAX-RS-based RESTCONF northbound. Installing it also installs
       ``odl-restconf-nb-jaxrs``.
   * - ``odl-restconf-all``
     - Compatibility aggregate that installs both the Netty-based features and the deprecated JAX-RS-based
       features. Use it only when both stacks are required.

The removed ``odl-restconf`` alias feature has been replaced by ``odl-restconf-nb``. Use
``odl-restconf-nb`` for RESTCONF itself, or ``odl-restconf-openapi`` when OpenAPI is also needed.

.. _netconf-connector:

Netconf-connector configuration
~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~

NETCONF connectors are configured directly through the usage of the
network-topology model. You can configure new NETCONF connectors both
through the NETCONF server for MD-SAL (port 2830) or RESTCONF. This guide
focuses on RESTCONF.

.. important::

    This guide uses the default Netty-based RESTCONF endpoint,
    ``http://localhost:8182/restconf``, which is activated by installing the ``odl-restconf-nb`` Karaf
    feature. The deprecated JAX-RS-based endpoint is available through ``odl-restconf-nb-jaxrs`` and is
    typically exposed as ``http://localhost:8181/rests``.

    Resources for configuration and operational datastores start with ``/restconf/data/``, for example
    ``http://localhost:8182/restconf/data/network-topology:network-topology`` returns both datastores. Use
    the ``content`` query parameter to distinguish between them:
    ``http://localhost:8182/restconf/data/network-topology:network-topology?content=config`` for the
    configuration datastore and
    ``http://localhost:8182/restconf/data/network-topology:network-topology?content=nonconfig`` for the
    operational datastore.

    If a data node in the path expression is a YANG leaf-list or list node, the path segment has to be
    constructed by having the leaf-list or list node name, followed by an "=" character, then followed by the
    leaf-list or list value. Reserved characters in the value must be percent-encoded, for example ``/`` as ``%2F``.
    The following URL retrieves configuration datastore data for the ``topology-netconf`` value of the topology list:
    ``http://localhost:8182/restconf/data/network-topology:network-topology/topology=topology-netconf?content=config``

HTTP Protocol Support (HTTP/1.1, HTTP/2, HTTP/3)
^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

OpenDaylight's RESTCONF northbound and Event Stream (SSE) interfaces
seamlessly support HTTP/1.1, HTTP/2, and HTTP/3. Because the protocol
semantics are handled natively by the transport layer, RESTCONF requests,
responses, and SSE event payloads remain exactly the same across all versions.

**Protocol Requirements:**

* **HTTP/3 requires HTTPS:** HTTP/3 is built on QUIC, which mandates built-in
  TLS. To use HTTP/3, you must configure TLS by supplying the
  ``tls-certificate`` and ``tls-private-key`` parameters in the
  ``org.opendaylight.restconf.nb.rfc8040`` configuration. You must also use
  ``https://`` instead of ``http://`` in your RESTCONF URLs.
* **HTTP/3 uses UDP and Alt-Svc:** Because HTTP/3 operates over QUIC (UDP),
  standard clients discover it via the Alternative Service (``Alt-Svc``)
  header during an initial TCP connection. When TLS is configured, OpenDaylight
  automatically advertises HTTP/3 on the configured ``bind-port`` with a default
  ``http3-alt-svc-max-age`` of 3600 seconds (set this to 0 to explicitly disable
  it).
* **HTTP/2 Cleartext Support:** HTTP/2 can be used over encrypted connections
  (HTTPS) or over standard cleartext (HTTP) using the HTTP/2 Cleartext (h2c)
  upgrade mechanism.
* **Client Capabilities:** Ensure your REST client (e.g., cURL, Postman) is
  configured to negotiate HTTP/2 (``--http2``) or HTTP/3 (``--http3``).

**Stream Multiplexing:**

Unlike HTTP/1.1, HTTP/2 and HTTP/3 handle concurrent requests by multiplexing
them into isolated child streams over a single connection. This drastically
reduces the overhead of establishing multiple TCP connections while ensuring
isolated state and authentication per stream.

**Advanced Transport Configuration:**

The underlying transport layer allows tuning for optimal memory and network
performance, particularly when dealing with massive datastores or continuous
event streams. These parameters are described in `Restconf northbound configuration`_

Preconditions
^^^^^^^^^^^^^

1. OpenDaylight is running

2. In Karaf, you must have the ``odl-netconf-topology`` or
   ``odl-netconf-clustered-topology`` feature installed.

3. Feature ``odl-restconf-nb`` must be installed. If you are intentionally using the deprecated JAX-RS stack,
   install ``odl-restconf-nb-jaxrs`` instead and use its configured RESTCONF root in request URLs.

Spawning new NETCONF connectors
^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

To create a new NETCONF connector you need to send the following PUT request
to RESTCONF:

.. list-table::
   :widths: 1 5

   * - rfc8040
     - http://localhost:8182/restconf/data/network-topology:network-topology/topology=topology-netconf/node=new-netconf-device

You could use the same body to create the new  NETCONF connector with a POST
without specifying the node in the URL:

.. list-table::
   :widths: 1 5

   * - rfc8040
     - http://localhost:8182/restconf/data/network-topology:network-topology/topology=topology-netconf

Payload for password authentication:

.. tabs::

   .. tab:: XML

      **Content-type:** ``application/xml``

      **Accept:** ``application/xml``

      **Authentication:** ``admin:admin``

      .. code-block:: xml

         <node xmlns="urn:TBD:params:xml:ns:yang:network-topology">
           <node-id>new-netconf-device</node-id>
             <netconf-node xmlns="urn:opendaylight:netconf-node-topology">
             <host xmlns="urn:opendaylight:netconf-node-topology">127.0.0.1</host>
             <port xmlns="urn:opendaylight:netconf-node-topology">17830</port>
             <login-password-unencrypted xmlns="urn:opendaylight:netconf-node-topology">
               <username xmlns="urn:opendaylight:netconf-node-topology">admin</username>
               <password xmlns="urn:opendaylight:netconf-node-topology">admin</password>
             </login-password-unencrypted>
             <tcp-only xmlns="urn:opendaylight:netconf-node-topology">false</tcp-only>
             <!-- non-mandatory fields with default values, you can safely remove these if you do not wish to override any of these values-->
             <reconnect-on-changed-schema xmlns="urn:opendaylight:netconf-node-topology">false</reconnect-on-changed-schema>
             <connection-timeout-millis xmlns="urn:opendaylight:netconf-node-topology">20000</connection-timeout-millis>
             <max-connection-attempts xmlns="urn:opendaylight:netconf-node-topology">0</max-connection-attempts>
             <min-backoff-millis xmlns="urn:opendaylight:netconf-node-topology">2000</min-backoff-millis>
             <max-backoff-millis xmlns="urn:opendaylight:netconf-node-topology">1800000</max-backoff-millis>
             <backoff-multiplier xmlns="urn:opendaylight:netconf-node-topology">1.5</backoff-multiplier>
             <!-- keepalive-delay set to 0 turns off keepalives-->
             <keepalive-delay xmlns="urn:opendaylight:netconf-node-topology">120</keepalive-delay>
           </netconf-node>
         </node>

   .. tab:: JSON

      **Content-type:** ``application/json``

      **Accept:** ``application/json``

      **Authentication:** ``admin:admin``

      .. code-block:: json

         {
             "node": [
                 {
                     "node-id": "new-netconf-device",
                     "netconf-node":{
                         "netconf-node-topology:port": 17830,
                         "netconf-node-topology:reconnect-on-changed-schema": false,
                         "netconf-node-topology:connection-timeout-millis": 20000,
                         "netconf-node-topology:tcp-only": false,
                         "netconf-node-topology:max-connection-attempts": 0,
                         "netconf-node-topology:login-password-unencrypted": {
                            "netconf-node-topology:username": "admin",
                            "netconf-node-topology:password": "admin"
                         },
                         "netconf-node-topology:host": "127.0.0.1",
                         "netconf-node-topology:min-backoff-millis": 2000,
                         "netconf-node-topology:max-backoff-millis": 1800000,
                         "netconf-node-topology:backoff-multiplier": 1.5,
                         "netconf-node-topology:keepalive-delay": 120
                     }
                 }
             ]
         }

.. note::

    You have the option to use the 'login-password' configuration for authentication as shown below:

    .. code-block:: json

        "login-password": {
            "netconf-node-topology:username": "netconf",
            "netconf-node-topology:password": "c5R3aLBss7J8T2VC3pEeAQ=="
        }

    In OpenDaylight's configuration, the AAAEncryptionServiceImpl generates a new encryption key with
    each application build. You can use this method if you have access to the current encryption key.
    Additionally, it is important to ensure that the entire password is encoded in base64 format and
    that its length is a multiple of 16 bytes for successful authentication.

There is also option of using key-based authentication instead
of password. First we need to create key in datastore. How to do
this is described in the `Netconf-keystore configuration`_ section,
where you find the necessary RPC to add keystore entries.

Payload for key-based authentication via SSH:

.. tabs::

   .. tab:: XML

      **Content-type:** ``application/xml``

      **Accept:** ``application/xml``

      **Authentication:** ``admin:admin``

      .. code-block:: xml

         <node xmlns="urn:TBD:params:xml:ns:yang:network-topology">
           <node-id>new-netconf-device</node-id>
           <netconf-node xmlns="urn:opendaylight:netconf-node-topology">
             <host xmlns="urn:opendaylight:netconf-node-topology">127.0.0.1</host>
             <port xmlns="urn:opendaylight:netconf-node-topology">17830</port>
             <key-based xmlns="urn:opendaylight:netconf-node-topology">
               <username xmlns="urn:opendaylight:netconf-node-topology">admin</username>
               <key-id xmlns="urn:opendaylight:netconf-node-topology">key-id</password>
             </key-based>
             <tcp-only xmlns="urn:opendaylight:netconf-node-topology">false</tcp-only>
             <!-- non-mandatory fields with default values, you can safely remove these if you do not wish to override any of these values-->
             <reconnect-on-changed-schema xmlns="urn:opendaylight:netconf-node-topology">false</reconnect-on-changed-schema>
             <connection-timeout-millis xmlns="urn:opendaylight:netconf-node-topology">20000</connection-timeout-millis>
             <max-connection-attempts xmlns="urn:opendaylight:netconf-node-topology">0</max-connection-attempts>
             <min-backoff-millis xmlns="urn:opendaylight:netconf-node-topology">2000</min-backoff-millis>
             <max-backoff-millis xmlns="urn:opendaylight:netconf-node-topology">1800000</max-backoff-millis>
             <backoff-multiplier xmlns="urn:opendaylight:netconf-node-topology">1.5</backoff-multiplier>
             <!-- keepalive-delay set to 0 turns off keepalives-->
             <keepalive-delay xmlns="urn:opendaylight:netconf-node-topology">120</keepalive-delay>
           </netconf-node>
         </node>

   .. tab:: JSON

      **Content-type:** ``application/json``

      **Accept:** ``application/json``

      **Authentication:** ``admin:admin``

      .. code-block:: json

         {
             "node": [
                 {
                     "node-id": "new-netconf-device",
                     "netconf-node":{
                         "netconf-node-topology:port": 17830,
                         "netconf-node-topology:reconnect-on-changed-schema": false,
                         "netconf-node-topology:connection-timeout-millis": 20000,
                         "netconf-node-topology:tcp-only": false,
                         "netconf-node-topology:max-connection-attempts": 0,
                         "netconf-node-topology:key-based": {
                            "netconf-node-topology:username": "admin",
                            "netconf-node-topology:key-id": "key-id"
                         },
                         "netconf-node-topology:host": "127.0.0.1",
                         "netconf-node-topology:min-backoff-millis": 2000,
                         "netconf-node-topology:max-backoff-millis": 1800000,
                         "netconf-node-topology:backoff-multiplier": 1.5,
                         "netconf-node-topology:keepalive-delay": 120
                     }
                 }
             ]
         }

Connecting via TLS protocol is similar to SSH. First setup keystore
by using three RPCs from `Netconf-keystore configuration`_
to add a client private key, associate a private key with a client and CA
certificate chain, and add a list of trusted CA and server certificates.
Only after that we can process and create a new NETCONF connector you need
to send the following PUT request.

Payload for key-based authentication via TLS:

.. tabs::

   .. tab:: XML

      **Content-type:** ``application/xml``

      **Accept:** ``application/xml``

      **Authentication:** ``admin:admin``

      .. code-block:: xml

         <node xmlns="urn:TBD:params:xml:ns:yang:network-topology">
           <node-id>new-netconf-device</node-id>
           <netconf-node xmlns="urn:opendaylight:netconf-node-topology">
             <host xmlns="urn:opendaylight:netconf-node-topology">127.0.0.1</host>
             <port xmlns="urn:opendaylight:netconf-node-topology">17830</port>
             <key-based xmlns="urn:opendaylight:netconf-node-topology">
               <username xmlns="urn:opendaylight:netconf-node-topology">admin</username>
               <key-id xmlns="urn:opendaylight:netconf-node-topology">key-id</key-id>
             </key-based>
             <tcp-only xmlns="urn:opendaylight:netconf-node-topology">false</tcp-only>
             <!-- non-mandatory fields with default values, you can safely remove these if you do not wish to override any of these values-->
             <reconnect-on-changed-schema xmlns="urn:opendaylight:netconf-node-topology">false</reconnect-on-changed-schema>
             <connection-timeout-millis xmlns="urn:opendaylight:netconf-node-topology">20000</connection-timeout-millis>
             <max-connection-attempts xmlns="urn:opendaylight:netconf-node-topology">0</max-connection-attempts>
             <min-backoff-millis xmlns="urn:opendaylight:netconf-node-topology">2000</min-backoff-millis>
             <max-backoff-millis xmlns="urn:opendaylight:netconf-node-topology">1800000</max-backoff-millis>
             <backoff-multiplier xmlns="urn:opendaylight:netconf-node-topology">1.5</backoff-multiplier>
             <!-- keepalive-delay set to 0 turns off keepalives-->
             <keepalive-delay xmlns="urn:opendaylight:netconf-node-topology">120</keepalive-delay>
             <protocol xmlns="urn:opendaylight:netconf-node-topology">
               <name xmlns="urn:opendaylight:netconf-node-topology">TLS</name>
               <key-id xmlns="urn:opendaylight:netconf-node-topology">key-id1</key-id>
               <key-id xmlns="urn:opendaylight:netconf-node-topology">key-id2</key-id>
             </protocol>
           </netconf-node>
         </node>

   .. tab:: JSON

      **Content-type:** ``application/json``

      **Accept:** ``application/json``

      **Authentication:** ``admin:admin``

      .. code-block:: json

         {
             "node": [
                 {
                     "node-id": "new-netconf-device",
                     "netconf-node":{
                         "netconf-node-topology:port": 17830,
                         "netconf-node-topology:reconnect-on-changed-schema": false,
                         "netconf-node-topology:connection-timeout-millis": 20000,
                         "netconf-node-topology:tcp-only": false,
                         "netconf-node-topology:max-connection-attempts": 0,
                         "netconf-node-topology:key-based": {
                            "netconf-node-topology:username": "admin",
                            "netconf-node-topology:key-id": "key-id"
                         },
                         "netconf-node-topology:host": "127.0.0.1",
                         "netconf-node-topology:min-backoff-millis": 2000,
                         "netconf-node-topology:max-backoff-millis": 1800000,
                         "netconf-node-topology:backoff-multiplier": 1.5,
                         "netconf-node-topology:keepalive-delay": 120,
                         "protocol": {
                            "name": "TLS",
                            "key-id": ["key-id1", "key-id2"]
                         }
                     }
                 }
             ]
         }


Note that the device name in <node-id> element must match the last
element of the restconf URL. <key-id> inside protocol node is optional and
used only in case of TLS protocol to specify set of keys that will be used
for TLS connection. If you don't specify this set, then all keys inside of
the keystore will be used. Also <key-id> for key based credentials and
<key-id> inside protocol node may or may not refer to the same key.

Reconfiguring an existing connector
^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

The steps to reconfigure an existing connector are exactly the same as
when spawning a new connector. The old connection will be disconnected
and a new connector with the new configuration will be created. This needs
to be done with a PUT request because the node already exists. A POST
request will fail for that reason.

Additionally, a PATCH request can be used to modify an existing
configuration. Both YANG Patch (`RFC-8072 <https://www.rfc-editor.org/rfc/rfc8072>`__)
and plain PATCH (`RFC-8040 <https://www.rfc-editor.org/rfc/rfc8040#section-4.6.1>`__)
are supported. The URL is the same as in the PUT examples above. YANG Patch
wraps multiple suboperations that execute sequentially and atomically
and can target multiple subresources in one request.

YANG Patch request with a single merge edit to modify the password entry:

.. tabs::

   .. tab:: XML

      **Content-type:** ``application/yang-patch+xml``

      **Accept:** ``application/yang-data+xml``

      **Authentication:** ``admin:admin``

      .. code-block:: xml

         <yang-patch xmlns="urn:ietf:params:xml:ns:yang:ietf-yang-patch">
           <patch-id>0</patch-id>
           <edit>
             <edit-id>edit1</edit-id>
             <operation>merge</operation>
             <target>/</target>
             <value>
               <node xmlns="urn:TBD:params:xml:ns:yang:network-topology">
                 <node-id>new-netconf-device</node-id>
                 <netconf-node xmlns="urn:opendaylight:netconf-node-topology">
                   <login-password-unencrypted>
                     <password>newpassword</password>
                   </login-password-unencrypted>
                 </netconf-node>
               </node>
             </value>
           </edit>
         </yang-patch>

   .. tab:: JSON

      **Content-type:** ``application/yang-patch+json``

      **Accept:** ``application/yang-data+json``

      **Authentication:** ``admin:admin``

      .. code-block:: json

         {
           "ietf-yang-patch:yang-patch": {
             "patch-id": "0",
             "edit": [
               {
                 "edit-id": "edit1",
                 "operation": "merge",
                 "target": "/",
                 "value": {
                   "network-topology:node": [
                     {
                       "node-id": "new-netconf-device",
                       "netconf-node-topology:netconf-node": {
                         "login-password-unencrypted": {
                           "password": "newpassword"
                         }
                       }
                     }
                   ]
                 }
               }
             ]
           }
         }

The plain PATCH mechanism merges the contents of the message-body
with one target resource. Plain PATCH can be used to create or update,
but not delete, a child resource within the target resource.

Plain PATCH request to modify the password entry:

.. tabs::

   .. tab:: XML

      **Content-type:** ``application/yang-data+xml``

      **Accept:** ``application/yang-data+xml``

      **Authentication:** ``admin:admin``

      .. code-block:: xml

         <node xmlns="urn:TBD:params:xml:ns:yang:network-topology">
           <node-id>new-netconf-device</node-id>
           <netconf-node xmlns="urn:opendaylight:netconf-node-topology">
             <login-password-unencrypted>
               <password>newpassword</password>
             </login-password-unencrypted>
           </netconf-node>
         </node>

   .. tab:: JSON

      **Content-type:** ``application/yang-data+json``

      **Accept:** ``application/yang-data+json``

      **Authentication:** ``admin:admin``

      .. code-block:: json

         {
           "network-topology:node": [
             {
               "node-id": "new-netconf-device",
               "netconf-node-topology:netconf-node": {
                 "login-password-unencrypted": {
                   "password": "newpassword"
                 }
               }
             }
           ]
         }

Deleting an existing connector
^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

To remove an already configured NETCONF connector you need to send a
DELETE request to the same PUT request URL that was used to create the
device:

.. list-table::
   :widths: 1 5

   * - rfc8040
     - http://localhost:8182/restconf/data/network-topology:network-topology/topology=topology-netconf/node=new-netconf-device

.. note::

    No body is needed to delete the node/device

Connecting to a device not supporting NETCONF monitoring
^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

The netconf-connector in OpenDaylight relies on ietf-netconf-monitoring
support when connecting to remote NETCONF device. The
ietf-netconf-monitoring support allows netconf-connector to list and
download all YANG schemas that are used by the device. NETCONF connector
can only communicate with a device if it knows the set of used schemas
(or at least a subset). However, some devices use YANG models internally
but do not support NETCONF monitoring. Netconf-connector can also
communicate with these devices, but you have to side load the necessary
yang models into OpenDaylight’s YANG model cache for netconf-connector.
In general there are 2 situations you might encounter:

**1. NETCONF device does not support ietf-netconf-monitoring but it does
list all its YANG models as capabilities in HELLO message**

This could be a device that internally uses only ietf-inet-types YANG
model with revision 2010-09-24. In the HELLO message that is sent from
this device there is this capability reported:

::

    urn:ietf:params:xml:ns:yang:ietf-inet-types?module=ietf-inet-types&revision=2010-09-24

**For such devices you only need to put the schema into folder
cache/schema inside your Karaf distribution.**

.. important::

    The file with YANG schema for ietf-inet-types has to be called
    ietf-inet-types@2010-09-24.yang. It is the required naming format of
    the cache.

**2. NETCONF device does not support ietf-netconf-monitoring and it does
NOT list its YANG models as capabilities in HELLO message**

Compared to device that lists its YANG models in HELLO message, in this
case there would be no capability with ietf-inet-types in the HELLO
message. This type of device basically provides no information about the
YANG schemas it uses so its up to the user of OpenDaylight to properly
configure netconf-connector for this device.

Netconf-connector has an optional configuration attribute called
yang-module-capabilities and this attribute can contain a list of "YANG
module based" capabilities. So by setting this configuration attribute,
it is possible to override the "yang-module-based" capabilities reported
in HELLO message of the device. To do this, we need to modify the
configuration of netconf-connector like in the example below:

.. tabs::

   .. tab:: XML

      **Content-type:** ``application/xml``

      **Accept:** ``application/xml``

      **Authentication:** ``admin:admin``

      .. code-block:: xml

         <node xmlns="urn:TBD:params:xml:ns:yang:network-topology">
           <node-id>r5</node-id>
           <netconf-node xmlns="urn:opendaylight:netconf-node-topology">
             <host xmlns="urn:opendaylight:netconf-node-topology">127.0.0.1</host>
             <port xmlns="urn:opendaylight:netconf-node-topology">8305</port>
             <login-password-unencrypted xmlns="urn:opendaylight:netconf-node-topology">
               <username xmlns="urn:opendaylight:netconf-node-topology">root</username>
               <password xmlns="urn:opendaylight:netconf-node-topology">root</password>
             </login-password-unencrypted>
             <tcp-only xmlns="urn:opendaylight:netconf-node-topology">false</tcp-only>
             <keepalive-delay xmlns="urn:opendaylight:netconf-node-topology">30</keepalive-delay>
             <yang-module-capabilities xmlns="urn:opendaylight:netconf-node-topology">
               <override>true</override>
               <capability xmlns="urn:opendaylight:netconf-node-topology">
                 urn:ietf:params:xml:ns:yang:ietf-inet-types?module=ietf-inet-types&amp;revision=2013-07-15
               </capability>
             </yang-module-capabilities>
           </netconf-node>
         </node>

   .. tab:: JSON

      **Content-type:** ``application/json``

      **Accept:** ``application/json``

      **Authentication:** ``admin:admin``

      .. code-block:: json

         {
             "node": [
                 {
                     "node-id": "device",
                     "netconf-node":{
                         "netconf-node-topology:host": "127.0.0.1",
                         "netconf-node-topology:login-password-unencrypted": {
                            "netconf-node-topology:password": "root",
                            "netconf-node-topology:username": "root"
                         },
                         "netconf-node-topology:yang-module-capabilities": {
                             "override": true,
                             "capability": [
                                 "urn:ietf:params:xml:ns:yang:ietf-inet-types?module=ietf-inet-types&revision=2013-07-15"
                             ]
                         },
                         "netconf-node-topology:port": 8305,
                         "netconf-node-topology:tcp-only": false,
                         "netconf-node-topology:keepalive-delay": 30
                     }
                 }
             ]
         }

**Remember to also put the YANG schemas into the cache folder.**

.. note::

    For putting multiple capabilities, you just need to replicate the
    capability element inside yang-module-capability element.
    Capability element is modeled as a leaf-list. With this
    configuration, we would make the remote device report usage of
    ietf-inet-types in the eyes of netconf-connector.

Connecting to a device supporting only NETCONF 1.0
^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

OpenDaylight is schema-based distribution and heavily depends on YANG
models. However some legacy NETCONF devices are not schema-based and
implement just RFC 4741. This type of device does not utilize YANG
models internally and OpenDaylight does not know how to communicate
with such devices, how to validate data, or what the semantics of data
are.

NETCONF connector can communicate also with these devices, but the
trade-offs are worsened possibilities in utilization of NETCONF
mountpoints. Using RESTCONF with such devices is not supported. Also
communicating with schemaless devices from application code is slightly
different.

To connect to schemaless device, there is a optional configuration option
in netconf-node-topology model called schemaless. You have to set this
option to true.

Clustered NETCONF connector
~~~~~~~~~~~~~~~~~~~~~~~~~~~

To spawn NETCONF connectors that are cluster-aware you need to install
the ``odl-netconf-clustered-topology`` karaf feature.

.. warning::

    The ``odl-netconf-topology`` and ``odl-netconf-clustered-topology``
    features are considered **INCOMPATIBLE**. They both manage the same
    space in the datastore and would issue conflicting writes if
    installed together.

Configuration of clustered NETCONF connectors works the same as the
configuration through the topology model in the previous section.

When a new clustered connector is configured the configuration gets
distributed among the member nodes and a NETCONF connector is spawned on
each node. From these nodes a master is chosen which handles the schema
download from the device and all the communication with the device. You
will be able to read/write to/from the device from all slave nodes due
to the proxy data brokers implemented.

You can use the ``odl-netconf-clustered-topology`` feature in a single
node scenario as well but the code that uses akka will be used, so for a
scenario where only a single node is used, ``odl-netconf-topology``
might be preferred.

Netconf-connector utilization
~~~~~~~~~~~~~~~~~~~~~~~~~~~~~

Once the connector is up and running, users can utilize the new mount
point instance. By using RESTCONF or from their application code. This
chapter deals with using RESTCONF and more information for app
developers can be found in the developers guide or in the official
tutorial application **ncmount** that can be found in the coretutorials
project:

-  https://github.com/opendaylight/coretutorials/tree/master/ncmount

Reading data from the device
^^^^^^^^^^^^^^^^^^^^^^^^^^^^

Just invoke (no body needed):

GET
http://localhost:8182/restconf/data/network-topology:network-topology/topology=topology-netconf/node=new-netconf-device/yang-ext:mount?content=nonconfig

This will return the entire content of operation datastore from the
device. To view just the configuration datastore, change **nonconfig**
in this URL to **config**.

Writing configuration data to the device
^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

In general, you cannot simply write any data you want to the device. The
data have to conform to the YANG models implemented by the device. In
this example we are adding a new interface-configuration to the mounted
device (assuming the device supports Cisco-IOS-XR-ifmgr-cfg YANG model).
In fact this request comes from the tutorial dedicated to the
**ncmount** tutorial app.

POST
http://localhost:8182/restconf/data/network-topology:network-topology/topology=topology-netconf/node=new-netconf-device/yang-ext:mount/Cisco-IOS-XR-ifmgr-cfg:interface-configurations

::

    <interface-configuration xmlns="http://cisco.com/ns/yang/Cisco-IOS-XR-ifmgr-cfg">
        <active>act</active>
        <interface-name>mpls</interface-name>
        <description>Interface description</description>
        <bandwidth>32</bandwidth>
        <link-status></link-status>
    </interface-configuration>

Should return 200 response code with no body.

.. tip::

    This call is transformed into a couple of NETCONF RPCs. Resulting
    NETCONF RPCs that go directly to the device can be found in the
    OpenDaylight logs after invoking ``log:set TRACE
    org.opendaylight.controller.sal.connect.netconf`` in the Karaf
    shell. Seeing the NETCONF RPCs might help with debugging.

This request is very similar to the one where we spawned a new netconf
device. That’s because we used the loopback netconf-connector to write
configuration data into config-subsystem datastore and config-subsystem
picked it up from there.

Invoking custom RPC
^^^^^^^^^^^^^^^^^^^

Devices can implement any additional RPC and as long as it provides YANG
models for it, it can be invoked from OpenDaylight. Following example
shows how to invoke the get-schema RPC (get-schema is quite common among
netconf devices). Invoke:

POST
http://localhost:8182/restconf/operations/network-topology:network-topology/topology=topology-netconf/node=new-netconf-device/yang-ext:mount/ietf-netconf-monitoring:get-schema

::

    <input xmlns="urn:ietf:params:xml:ns:yang:ietf-netconf-monitoring">
      <identifier>ietf-yang-types</identifier>
      <version>2013-07-15</version>
    </input>

This call should fetch the source for ietf-yang-types YANG model from
the mounted device.

Receiving Netconf Device Notifications on a http client
^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

Devices emit netconf alarms and notifications in certain situations, which can demand
attention from Device Administration. The notifications are received as Netconf messages on an
active Netconf session.

Opendaylight provides the way to stream the device notifications over a http session.

- Step 1: Mount the device (assume node name is test_device)

- Step 2: Wait for the device to be connected.

- Step 3: Create the Subscription for notification on the active session.

 .. code-block::

    POST
    http://localhost:8182/restconf/operations/network-topology:network-topology/topology=topology-netconf/node=test_device/yang-ext:mount/notifications:create-subscription
    Content-Type: application/json
    Accept: application/json

 .. code-block:: json

    {
      "input": {
        "stream": "NETCONF"
       }
    }

- Step 4: Create the http Stream for the events.

.. code-block::

    POST
    http://localhost:8182/restconf/operations/odl-device-notification:subscribe-device-notification
    Content-Type: application/json
    Accept: application/json

.. code-block:: json

    {
      "input": {
         "path":"/network-topology:network-topology/topology[topology-id='topology-netconf']/node[node-id='test_device']"
      }
    }

The response contains the stream name for reading the notifications.

.. code-block:: json

    {
       "odl-device-notification:output": {
            "stream-name": "urn:uuid:91e630ec-1324-4f57-bae3-0925b6d11ffd"
        }
    }

- Step 5: To receive notifications send GET request to url as follows:

.. code-block::

    http://localhost:8182/restconf/streams/{encoding}/{stream-name}

{stream-name} - being **stream-name** received in previous step

{encoding} - being desired encoding to be received, either "xml" or "json"

The request for xml encoding and **stream-name** from previous example would look like this:

.. code-block::

    GET
    http://localhost:8182/restconf/streams/xml/urn:uuid:91e630ec-1324-4f57-bae3-0925b6d11ffd
    Accept: text/event-stream


.. code-block:: xml

    : ping

    : ping

    : ping

    : ping

    : ping

    data: <notification xmlns="urn:ietf:params:xml:ns:netconf:notification:1.0"><eventTime>2022-06-17T07:01:08.60228Z</eventTime><netconf-session-start xmlns="urn:ietf:params:xml:ns:yang:ietf-netconf-notifications"><username>root</username><source-host>127.0.0.1</source-host><session-id>2</session-id></netconf-session-start></notification>

    data: <notification xmlns="urn:ietf:params:xml:ns:netconf:notification:1.0"><eventTime>2022-06-17T07:01:12.458258Z</eventTime><netconf-session-end xmlns="urn:ietf:params:xml:ns:yang:ietf-netconf-notifications"><username>root</username><source-host>127.0.0.1</source-host><termination-reason>closed</termination-reason><session-id>2</session-id></netconf-session-end></notification>

Change event notification subscription tutorial
-----------------------------------------------

Subscribing to data change notifications makes it possible to obtain
notifications about data manipulation (insert, change, delete) which are
done on any specified **path** of any specified **datastore** with
specific **scope**. In following examples *{odlAddress}* is address of
server where ODL is running and *{odlPort}* is port on which
OpenDaylight is running. OpenDaylight offers Server-Sent Events (SSE) method for receiving notifications.

SSE notifications subscription process
~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~

In this section we will learn what steps need to be taken in order to
successfully subscribe to data change event notifications.

Create stream
^^^^^^^^^^^^^

In order to use event notifications you first need to call RPC that
creates notification stream that you can later listen to. You need to
provide three parameters to this RPC:

-  **path**: data store path that you plan to listen to. You can
   register listener on containers, lists and leaves.

-  **datastore**: data store type. *OPERATIONAL* or *CONFIGURATION*.

-  **scope**: Represents scope of data change. Possible options are:

   -  BASE: only changes directly to the data tree node specified in the
      path will be reported

   -  ONE: changes to the node and to direct child nodes will be
      reported

   -  SUBTREE: changes anywhere in the subtree starting at the node will
      be reported

The RPC to create the stream can be invoked via RESTCONF like this:

::

    OPERATION: POST
    URI:  http://{odlAddress}:{odlPort}/restconf/operations/sal-remote:create-data-change-event-subscription
    HEADER: Content-Type=application/json
            Accept=application/json

.. code-block:: json

       {
           "input": {
               "path": "/toaster:toaster/toaster:toasterStatus",
               "sal-remote-augment:datastore": "OPERATIONAL",
               "sal-remote-augment:scope": "ONE"
           }
       }

The response should look something like this:

.. code-block:: json

    {
        "sal-remote:output": {
            "stream-name": "urn:uuid:b3db417c-0305-473d-b6c8-2da01c543171"
        }
    }

**stream-name** is important because you will need to use it when you
subscribe to the stream in the next step.

.. note::

    Internally, this will create a new listener for *stream-name* if it
    did not already exist.

Subscribe to stream
^^^^^^^^^^^^^^^^^^^

In order to subscribe to stream and obtain SSE location you need
to call *GET* on your stream path. The URI should generally be
`http://{odlAddress}:{odlPort}/restconf/data/ietf-restconf-monitoring:restconf-state/streams/stream={streamName}`,
where *{streamName}* is the *stream-name* parameter contained in
response from *create-data-change-event-subscription* RPC from the
previous step.

::

   OPERATION: GET
   URI: http://{odlAddress}:{odlPort}/restconf/data/ietf-restconf-monitoring:restconf-state/streams/stream=urn:uuid:b3db417c-0305-473d-b6c8-2da01c543171

The response should look something like this:

.. code-block:: json

    {
        "ietf-restconf-monitoring:stream": [
            {
                "name": "urn:uuid:b3db417c-0305-473d-b6c8-2da01c543171",
                "access": [
                    {
                        "encoding": "json",
                        "location": "http://127.0.0.1:8182/restconf/streams/json/urn:uuid:b3db417c-0305-473d-b6c8-2da01c543171"
                    },
                    {
                        "encoding": "xml",
                        "location": "http://127.0.0.1:8182/restconf/streams/xml/urn:uuid:b3db417c-0305-473d-b6c8-2da01c543171"
                    }
                ],
                "description": "Events occuring in OPERATIONAL datastore under /toaster:toaster/toasterStatus"
            }
        ]
    }

.. note::

    During this phase there is an internal check for to see if a
    listener for the *stream-name* from the URI exists. If not,
    new listener is registered with the DOM data broker.

Receive notifications
^^^^^^^^^^^^^^^^^^^^^

Once you got SSE location you can now connect to it and
start receiving data change events. You can choose which encoding to use.
The request should look something like this:

::

    curl -v -X GET  http://localhost:8182/restconf/streams/json/urn:uuid:b3db417c-0305-473d-b6c8-2da01c543171  -H "Content-Type: text/event-stream" -H "Authorization: Basic YWRtaW46YWRtaW4="

The subscription call may be modified with the following query parameters defined in the RESTCONF RFC:

-  `filter <https://www.rfc-editor.org/rfc/rfc8040#section-4.8.4>`__

-  `start-time <https://www.rfc-editor.org/rfc/rfc8040#section-4.8.7>`__

-  `end-time <https://www.rfc-editor.org/rfc/rfc8040#section-4.8.8>`__

In addition, the following ODL extension query parameter is supported:

:odl-leaf-nodes-only:
  If this parameter is set to "true", create and update notifications will only
  contain the leaf nodes modified instead of the entire subscription subtree.
  This can help in reducing the size of the notifications.

:odl-skip-notification-data:
  If this parameter is set to "true", create and update notifications will only
  contain modified leaf nodes without data.
  This can help in reducing the size of the notifications.

Subscription to YANG Notifications tutorial
-------------------------------------------

OpenDaylight's NETCONF implementation enables dynamic subscription management to receive notifications
about specific events or changes in the data tree. `RFC 8639 <https://www.rfc-editor.org/rfc/rfc8639>`__ provides
a standardized method for establishing, modifying, and terminating these subscriptions,
ensuring interoperability between different NETCONF clients and servers.

Establishing a Subscription
~~~~~~~~~~~~~~~~~~~~~~~~~~~

To establish a new subscription, use the establish-subscription RPC as defined
in `RFC-8650 <https://www.rfc-editor.org/rfc/rfc8650#section-a.1.1-1>`__.

POST request to:

.. code-block::

    http://localhost:8182/restconf/operations/ietf-subscribed-notifications:establish-subscription

.. tabs::

   .. tab:: XML

      **Content-type:** ``application/xml``

      **Accept:** ``application/xml``

      **Authentication:** ``admin:admin``

      .. code-block:: xml

          <input xmlns="urn:ietf:params:xml:ns:yang:ietf-subscribed-notifications">
            <stream>NETCONF</stream>
            <encoding>encode-xml</encoding>
            <stream-subtree-filter></ietf-vrrp:vrrp-protocol-error-event></stream-subtree-filter>
          </input>

   .. tab:: JSON

       **Content-type:** ``application/json``

       **Accept:** ``application/json``

       **Authentication:** ``admin:admin``

       .. code-block:: json

           {
              "ietf-subscribed-notifications:input": {
                  "stream": "NETCONF",
                  "encoding": "json",
                  "stream-subtree-filter": {
                      "ietf-vrrp:vrrp-protocol-error-event" : {}
                  },
              }
           }

Upon successful establishment, the server returns a subscription ID:

.. code-block:: json

    {
      "output": {
        "subscription-id": "2147483648"
      }
    }

Subtree Filtering in Subscriptions
~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~
Subscriptions can include filtering capabilities such as subtree filters to ensure that only
relevant notifications are sent to the client.
This filtering mechanism follows the subtree filter specification from `RFC-6241 <https://www.rfc-editor.org/rfc/rfc6241#section-6.4>`__.,
which provides flexibility in selecting specific subtrees or elements.
A subtree filter operates on the data structure of the event records within the stream.
By specifying containment nodes and selection nodes, you can fine-tune the notifications to include only the desired information.
The examples of filtering provided in this section are illustrative only and are not implemented by OpenDaylight.

Examples of Subtree Filtering
^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

Select the Entire <users> Subtree
'''''''''''''''''''''''''''''''''

This filter selects all data under the <users> subtree.
Use this when you want to include everything within a specific subtree in the notifications.

.. tabs::

   .. tab:: XML

      **Content-type:** ``application/xml``

      **Accept:** ``application/xml``

      **Authentication:** ``admin:admin``

      .. code-block:: xml

          <input xmlns="urn:ietf:params:xml:ns:yang:ietf-subscribed-notifications">
            <stream>NETCONF</stream>
            <encoding>xml</encoding>
            <stream-subtree-filter>
                <users/>
            </stream-subtree-filter>
          </input>

   .. tab:: JSON

       **Content-type:** ``application/json``

       **Accept:** ``application/json``

       **Authentication:** ``admin:admin``

       .. code-block:: json

           {
              "ietf-subscribed-notifications:input": {
                  "stream": "NETCONF",
                  "encoding": "encode-json",
                  "stream-subtree-filter": {
                      "users" : {}
                  },
              }
           }

Select Specific Elements within the <users> Subtree
'''''''''''''''''''''''''''''''''''''''''''''''''''

This filter retrieves only the <name> elements from each <user> within the <users> subtree.

.. tabs::

   .. tab:: XML

      **Content-type:** ``application/xml``

      **Accept:** ``application/xml``

      **Authentication:** ``admin:admin``

      .. code-block:: xml

          <input xmlns="urn:ietf:params:xml:ns:yang:ietf-subscribed-notifications">
            <stream>NETCONF</stream>
            <encoding>encode-xml</encoding>
            <stream-subtree-filter>
              <users>
                <user>
                  <name/>
                </user>
              </users>
            </stream-subtree-filter>
          </input>

   .. tab:: JSON

       **Content-type:** ``application/json``

       **Accept:** ``application/json``

       **Authentication:** ``admin:admin``

       .. code-block:: json

           {
             "ietf-subscribed-notifications:input": {
               "stream": "NETCONF",
               "encoding": "encode-json",
               "stream-subtree-filter": {
                 "users": {
                   "user": {
                     "name": {}
                   }
                 }
               }
             }
           }

Listening to Notifications
~~~~~~~~~~~~~~~~~~~~~~~~~~

Once a subscription is established, you can start listening to the stream of notifications.
To listen to the notifications for an established subscription, use the following RESTCONF URL format:

.. code-block::

    GET
    http://localhost:8182/subscriptions/{subscription-id}
    Accept: text/event-stream

Replace {subscription-id} with the ID returned in the establish-subscription RPC response.

Modifying a Subscription
~~~~~~~~~~~~~~~~~~~~~~~~

Modify an existing subscription to adjust parameters such as filtering XPath or encoding.

Use the modify-subscription RPC to change parameters on an active subscription:

POST request to:

.. code-block::

    http://localhost:8182/restconf/operations/ietf-subscribed-notifications:modify-subscription

.. tabs::

   .. tab:: XML

      **Content-type:** ``application/xml``

      **Accept:** ``application/xml``

      **Authentication:** ``admin:admin``

      .. code-block:: xml

          <input xmlns="urn:ietf:params:xml:ns:yang:ietf-subscribed-notifications">
            <subscription-id>2147483648</subscription-id>
            <stream-subtree-filter></ietf-vrrp:vrrp-protocol-error-event></stream-subtree-filter>
            <encoding>encode-xml</encoding>
          </input>

   .. tab:: JSON

       **Content-type:** ``application/json``

       **Accept:** ``application/json``

       **Authentication:** ``admin:admin``

       .. code-block:: json

           {
               "ietf-subscribed-notifications:input": {
                 "subscription-id": "2147483648",
                 "stream-subtree-filter": {
                     "/ietf-vrrp:vrrp-protocol-error-event" : {}
                 },
                 "encoding": "encode-xml"
               }
           }

Terminating a Subscription
~~~~~~~~~~~~~~~~~~~~~~~~~~
To terminate a subscription, you can either delete it (delete-subscription) or forcibly kill it (kill-subscription).

Using delete-subscription
^^^^^^^^^^^^^^^^^^^^^^^^^

This RPC allows a subscriber to delete a subscription that was previously created by the same subscriber who used the
'establish-subscription' RPC.

POST request to:

.. code-block::

    http://localhost:8182/restconf/operations/ietf-subscribed-notifications:modify-subscription

.. tabs::

   .. tab:: XML

      **Content-type:** ``application/xml``

      **Accept:** ``application/xml``

      **Authentication:** ``admin:admin``

      .. code-block:: xml

          <input xmlns="urn:ietf:params:xml:ns:yang:ietf-subscribed-notifications">
            <subscription-id>2147483648</subscription-id>
          </input>

   .. tab:: JSON

       **Content-type:** ``application/json``

       **Accept:** ``application/json``

       **Authentication:** ``admin:admin``

       .. code-block:: json

           {
               "ietf-subscribed-notifications:input": {
                 "subscription-id": "2147483648"
               }
           }

Using kill-subscription
^^^^^^^^^^^^^^^^^^^^^^^

The kill-subscription RPC forcibly removes a subscription, which is useful if
the subscription encounters persistent issues.

POST request to:

.. code-block::

    http://localhost:8182/restconf/operations/ietf-subscribed-notifications:kill-subscription

.. tabs::

   .. tab:: XML

      **Content-type:** ``application/xml``

      **Accept:** ``application/xml``

      **Authentication:** ``admin:admin``

      .. code-block:: xml

          <input xmlns="urn:ietf:params:xml:ns:yang:ietf-subscribed-notifications">
            <subscription-id>2147483648</subscription-id>
          </input>

   .. tab:: JSON

       **Content-type:** ``application/json``

       **Accept:** ``application/json``

       **Authentication:** ``admin:admin``

       .. code-block:: json

           {
               "ietf-subscribed-notifications:input": {
                 "subscription-id": "2147483648"
               }
           }

Netconf-keystore configuration
------------------------------

To configure the netconf-keystore, you need to send three RPCs
to add a client private key, associate a private key with a client and CA
certificate chain, and add a list of trusted CA and server certificates.

.. note::

    The netconf-keystore is a feature that is not enabled by default.
    To enable it, you need to install the ``odl-netconf-keystore`` feature.
    If you have already installed the ``odl-netconf-topology`` feature to connect
    to a device, you do not need to install the ``odl-netconf-keystore`` feature.

*Adding a client private key credential to the netconf-keystore*

.. code-block::

    POST /restconf/operations/netconf-keystore:add-keystore-entry
    Content-Type: application/json
    Accept: application/json

.. code-block:: json

  {
    "input": {
      "key-credential": [
        {
          "key-id": "example-client-key-id",
          "private-key": "PEM-format-private-key",
          "passphrase": "passphrase"
        }
      ]
    }
  }

*Associate a private key with a client and CA certificates chain*

.. code-block::

    POST /restconf/operations/netconf-keystore:add-private-key
    Content-Type: application/json
    Accept: application/json

.. code-block:: json

  {
    "input": {
      "private-key": [
        {
          "name": "example-client-key-id",
          "data": "key-data",
          "certificate-chain": [
            "certificate-data"
          ]
        }
      ]
    }
  }

*Add a list of trusted CA and server certificates*

.. code-block::

    POST /restconf/operations/netconf-keystore:add-trusted-certificate
    Content-Type: application/json
    Accept: application/json

.. code-block:: json

  {
    "input": {
      "trusted-certificate": [
        {
          "name": "example-ca-certificate",
          "certificate": "ca-certificate-data"
        },
        {
          "name": "example-server-certificate",
          "certificate": "server-certificate-data"
        }
      ]
    }
  }

.. note::

    All keys and certificates must be in PEM format with valid data,
    which means that the data must be base64 encoded and wrapped in the
    appropriate PEM header and footer.

    Example of PEM format:

    .. code-block::

        -----BEGIN CERTIFICATE-----
        Base64–encoded certificate
        -----END CERTIFICATE-----

Netconf-connector + Netopeer
~~~~~~~~~~~~~~~~~~~~~~~~~~~~

`Netopeer <https://github.com/cesnet/netopeer>`__ (an open-source
NETCONF server) can be used for testing/exploring NETCONF southbound in
OpenDaylight.

Netopeer installation
^^^^^^^^^^^^^^^^^^^^^

A `Docker <https://www.docker.com/>`__ container with netopeer will be
used in this guide. To install Docker and start the `netopeer
image <https://hub.docker.com/r/sysrepo/sysrepo-netopeer2>`__ perform
following steps:

1. Install docker https://docs.docker.com/get-started/

2. Start the netopeer image:

   ::

       docker run -it --name sysrepo -p 830:830 --rm sysrepo/sysrepo-netopeer2:latest

3. Verify netopeer is running by invoking (netopeer should send its
   HELLO message right away:

   ::

       ssh root@localhost -p 830 -s netconf
       (password root)

Mounting netopeer NETCONF server
^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

Preconditions:

-  OpenDaylight is started with features ``odl-restconf-all`` and
   ``odl-netconf-connector-all``.

-  Netopeer is up and running in docker

Now just follow the section: `Spawning new NETCONF connectors`_ for
password authentication.
In the payload change the:

-  name, e.g., to netopeer

-  username/password to your system credentials

-  ip to localhost

-  port to 830.

After netopeer is mounted successfully, its configuration can be read
using RESTCONF by invoking:

GET
http://localhost:8182/restconf/data/network-topology:network-topology/topology=topology-netconf/node=netopeer/yang-ext:mount?content:config

Mounting netopeer NETCONF server using key-based authentication SSH
^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

1. Install docker https://docs.docker.com/get-started/

2. Create RSA key pair - it will be user for connection.

3. Start the netopeer image(this command will also copy you pub key
   into docker container):

   ::

       docker run -dt -p 830:830 -v {path-to-pub-key}:/home/{netopeer-username}/.ssh/authorized_keys sysrepo/sysrepo-netopeer2:latest netopeer2-server -d -v 2

4. Verify netopeer is running by invoking (netopeer should send its
   HELLO message right away:

   ::

       ssh root@localhost -p 830 -s netconf
       (password root)

Now just follow the section: `Spawning new NETCONF connectors`_ for
key-based authentication(SSH) to create device.
In the payload change the:

-  name, e.g., to netopeer

-  username/password to your system credentials

-  ip to localhost

-  port to 830.

After netopeer is mounted successfully, its configuration can be read
using RESTCONF by invoking:

GET
http://localhost:8182/restconf/data/network-topology:network-topology/topology=topology-netconf/node=netopeer/yang-ext:mount?content:config

Mounting netopeer NETCONF server using key-based authentication TLS
^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

1. Install docker https://docs.docker.com/get-started/

2. Run netopeer2

   ::

       docker pull sysrepo/sysrepo-netopeer2
       docker run -it --name sysrepo -p 830:830 -p 6513:6513 --rm sysrepo/sysrepo-netopeer2:latest

3. Enable TLS communication on server netopeer2

   ::

       ssh root@localhost -p 830 -s netconf
       (type password root)

   After successful connecting to netopeer2 setup your
   TLS configuration xml
   (See: https://github.com/CESNET/netopeer2/tree/master/example_configuration).

4. Run ODL:

-  :~/netconf/karaf/target/assembly/bin$ ./karaf

-  feature:install odl-netconf-topology odl-restconf-nb

5. Set up ODL netconf keystore

   To setup keystore is needed to send three RPCs from
   `Netconf-keystore configuration`_ section
   to add a client private key, associate a private key with a client and CA
   certificates chain and add a list of trusted CA and server certificates.

Now just follow the section: `Spawning new NETCONF connectors`_ for
key-based authentication(TLS) to create device.
In the payload change the:

-  name, e.g., to netopeer

-  username/password to your system credentials

-  ip to localhost

-  port to 6513.

After netopeer is mounted successfully, its configuration can be read
using RESTCONF by invoking:

GET
http://localhost:8182/restconf/data/network-topology:network-topology/topology=topology-netconf/node=netopeer/yang-ext:mount?content:config

SSH transport configuration
---------------------------

Configuration of SSH transport parameters offers control over which algorithms are advertised when
SSH connection is established with NETCONF device. This can be useful for example when connecting device
which supports only legacy algorithms or when some security guidelines have to be satisfied.

This configuration can be device specific or topology default values can be configured, too.

Topology default configuration
~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~
Topology default configuration is used for every device without its own specific configuration.
Modifying this configuration will result in reconnection of all devices and new configuration will be used.

To access initial or modified topology default configuration invoke GET request to:

.. code-block::

    http://localhost:8182/restconf/data/network-topology:network-topology/topology=topology-netconf/topology-types/netconf-node-topology:topology-netconf/ssh-transport-topology-parameters

To change this configuration use PUT request to:

.. code-block::

    http://localhost:8182/restconf/data/network-topology:network-topology/topology=topology-netconf/topology-types/netconf-node-topology:topology-netconf/ssh-transport-topology-parameters

.. tabs::

   .. tab:: XML

      **Content-type:** ``application/xml``

      **Accept:** ``application/xml``

      .. code-block:: xml

        <ssh-transport-topology-parameters xmlns="urn:opendaylight:netconf-node-topology">
            <mac>
                <mac-alg>hmac-sha2-256</mac-alg>
                <mac-alg>hmac-sha2-512</mac-alg>
                <mac-alg>hmac-sha1</mac-alg>
            </mac>
            <host-key>
                <host-key-alg>ecdsa-sha2-nistp256</host-key-alg>
                <host-key-alg>ecdsa-sha2-nistp384</host-key-alg>
                <host-key-alg>ecdsa-sha2-nistp521</host-key-alg>
                <host-key-alg>ssh-ed25519</host-key-alg>
                <host-key-alg>rsa-sha2-512</host-key-alg>
                <host-key-alg>rsa-sha2-256</host-key-alg>
                <host-key-alg>ssh-rsa</host-key-alg>
            </host-key>
            <encryption>
                <encryption-alg>chacha20-poly1305</encryption-alg>
                <encryption-alg>aes128-ctr</encryption-alg>
                <encryption-alg>aes192-ctr</encryption-alg>
                <encryption-alg>aes256-ctr</encryption-alg>
                <encryption-alg>AEAD_AES_128_GCM</encryption-alg>
                <encryption-alg>AEAD_AES_256_GCM</encryption-alg>
                <encryption-alg>aes128-cbc</encryption-alg>
                <encryption-alg>aes192-cbc</encryption-alg>
                <encryption-alg>aes256-cbc</encryption-alg>
            </encryption>
            <key-exchange>
                <key-exchange-alg>sntrup761x25519-sha512</key-exchange-alg>
                <key-exchange-alg>mlkem768x25519-sha256</key-exchange-alg>
                <key-exchange-alg>mlkem1024nistp384-sha384</key-exchange-alg>
                <key-exchange-alg>mlkem768nistp256-sha256</key-exchange-alg>
                <key-exchange-alg>curve25519-sha256</key-exchange-alg>
                <key-exchange-alg>curve448-sha512</key-exchange-alg>
                <key-exchange-alg>ecdh-sha2-nistp521</key-exchange-alg>
                <key-exchange-alg>ecdh-sha2-nistp384</key-exchange-alg>
                <key-exchange-alg>ecdh-sha2-nistp256</key-exchange-alg>
                <key-exchange-alg>diffie-hellman-group-exchange-sha256</key-exchange-alg>
                <key-exchange-alg>diffie-hellman-group18-sha512</key-exchange-alg>
                <key-exchange-alg>diffie-hellman-group17-sha512</key-exchange-alg>
                <key-exchange-alg>diffie-hellman-group16-sha512</key-exchange-alg>
                <key-exchange-alg>diffie-hellman-group15-sha512</key-exchange-alg>
                <key-exchange-alg>diffie-hellman-group14-sha256</key-exchange-alg>
            </key-exchange>
        </ssh-transport-topology-parameters>

   .. tab:: JSON

      **Content-type:** ``application/json``

      **Accept:** ``application/json``

      .. code-block:: json

         {
            "netconf-node-topology:ssh-transport-topology-parameters": {
                "mac": {
                    "mac-alg": [
                        "hmac-sha2-256",
                        "hmac-sha2-512",
                        "hmac-sha1"
                    ]
                },
                "host-key": {
                    "host-key-alg": [
                        "ecdsa-sha2-nistp256",
                        "ecdsa-sha2-nistp384",
                        "ecdsa-sha2-nistp521",
                        "ssh-ed25519",
                        "rsa-sha2-512",
                        "rsa-sha2-256",
                        "ssh-rsa"
                    ]
                },
                "encryption": {
                    "encryption-alg": [
                        "chacha20-poly1305",
                        "aes128-ctr",
                        "aes192-ctr",
                        "aes256-ctr",
                        "AEAD_AES_128_GCM",
                        "AEAD_AES_256_GCM",
                        "aes128-cbc",
                        "aes192-cbc",
                        "aes256-cbc"
                    ]
                },
                "key-exchange": {
                    "key-exchange-alg": [
                        "sntrup761x25519-sha512",
                        "mlkem768x25519-sha256",
                        "mlkem1024nistp384-sha384",
                        "mlkem768nistp256-sha256",
                        "curve25519-sha256",
                        "curve448-sha512",
                        "ecdh-sha2-nistp521",
                        "ecdh-sha2-nistp384",
                        "ecdh-sha2-nistp256",
                        "diffie-hellman-group-exchange-sha256",
                        "diffie-hellman-group18-sha512",
                        "diffie-hellman-group17-sha512",
                        "diffie-hellman-group16-sha512",
                        "diffie-hellman-group15-sha512",
                        "diffie-hellman-group14-sha256"
                    ]
                }
            }
        }

For custom list of advertised algorithms, exact algorithm names can be found in yang enums defined by RFC9644 RFC:
iana-ssh-encryption-algs, iana-ssh-key-exchange-algs, iana-ssh-mac-algs, iana-ssh-public-key-algs accessible
`here <https://github.com/opendaylight/ietf/tree/master/model/iana>`__.

Not all algorithms listed are supported by ODL, supported algorithms can be found
`here <https://github.com/apache/mina-sshd/blob/master/docs/standards.md>`__
or listed in map inside relevant implementations of
`AlgorithmPolicy <https://github.com/opendaylight/netconf/blob/master/transport/transport-ssh/src/main/java/org
/opendaylight/netconf/transport/ssh/AlgorithmPolicy.java>`__ class.

Device specific configuration
~~~~~~~~~~~~~~~~~~~~~~~~~~~~~

Device specific configuration can be set when mounting device or later with PUT request to:

.. code-block::

    http://localhost:8182/restconf/data/network-topology:network-topology/topology=topology-netconf/node=17830-sim-device

.. tabs::

   .. tab:: XML

      **Content-type:** ``application/xml``

      **Accept:** ``application/xml``

      .. code-block:: xml

         <node xmlns="urn:TBD:params:xml:ns:yang:network-topology">
           <node-id>17830-sim-device</node-id>
           <netconf-node xmlns="urn:opendaylight:netconf-node-topology">
             <host xmlns="urn:opendaylight:netconf-node-topology">127.0.0.1</host>
             <port xmlns="urn:opendaylight:netconf-node-topology">17830</port>
             <login-password-unencrypted xmlns="urn:opendaylight:netconf-node-topology">
               <username xmlns="urn:opendaylight:netconf-node-topology">admin</username>
               <password xmlns="urn:opendaylight:netconf-node-topology">admin</password>
             </login-password-unencrypted>
             <tcp-only xmlns="urn:opendaylight:netconf-node-topology">false</tcp-only>
             <!-- non-mandatory fields with default values, you can safely remove these if you do not wish to override any of these values-->
             <reconnect-on-changed-schema xmlns="urn:opendaylight:netconf-node-topology">false</reconnect-on-changed-schema>
             <connection-timeout-millis xmlns="urn:opendaylight:netconf-node-topology">20000</connection-timeout-millis>
             <max-connection-attempts xmlns="urn:opendaylight:netconf-node-topology">0</max-connection-attempts>
             <min-backoff-millis xmlns="urn:opendaylight:netconf-node-topology">2000</min-backoff-millis>
             <max-backoff-millis xmlns="urn:opendaylight:netconf-node-topology">1800000</max-backoff-millis>
             <backoff-multiplier xmlns="urn:opendaylight:netconf-node-topology">1.5</backoff-multiplier>
             <!-- keepalive-delay set to 0 turns off keepalives-->
             <keepalive-delay xmlns="urn:opendaylight:netconf-node-topology">120</keepalive-delay>
             <protocol>
               <ssh-transport-parameters>
                 <mac>
                   <mac-alg>hmac-sha2-256</mac-alg>
                 </mac>
                 <host-key>
                   <host-key-alg>rsa-sha2-512</host-key-alg>
                 </host-key>
                 <encryption>
                   <encryption-alg>aes256-ctr</encryption-alg>
                 </encryption>
                 <key-exchange>
                   <key-exchange-alg>diffie-hellman-group18-sha512</key-exchange-alg>
                 </key-exchange>
               </ssh-transport-parameters>
            </protocol>
           </netconf-node>
        </node>

   .. tab:: JSON

      **Content-type:** ``application/json``

      **Accept:** ``application/json``

      .. code-block:: json

        {
          "node": [
            {
                "node-id": "17830-sim-device",
                "netconf-node": {
                    "netconf-node-topology:host": "127.0.0.1",
                    "netconf-node-topology:port": 17830,
                    "netconf-node-topology:keepalive-delay": 30,
                    "netconf-node-topology:schemaless": false,
                    "netconf-node-topology:tcp-only": false,
                    "netconf-node-topology:protocol": {
                    "ssh-transport-parameters": {
                        "host-key": {
                            "host-key-alg": [
                                "rsa-sha2-512"
                            ]
                        },
                        "key-exchange": {
                            "key-exchange-alg": [
                                "diffie-hellman-group18-sha512"
                            ]
                        },
                        "encryption": {
                            "encryption-alg": [
                                "aes256-ctr"
                            ]
                        },
                        "mac": {
                            "mac-alg": [
                                "hmac-sha2-256"
                            ]
                        }
                    },
                    "netconf-node-topology:login-password-unencrypted": {
                        "password": "admin",
                        "username": "admin"
                    }
                }
            }
          ]
        }

This configuration overrides topology default and if left empty topology default are used. Modifying this configuration
will result in device immediate reconnection with new config being used.

Showing negotiated SSH parameters
~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~

After the device successfully connects, the negotiated SSH transport parameters
are stored in the operational datastore. They can be examined by invoking:

GET http://localhost:8182/restconf/data/network-topology:network-topology/topology=topology-netconf/node=17830-sim-device?content=nonconfig

The response shows the negotiated algorithms in the
negotiated-ssh-transport-parameters container:

.. tabs::

   .. tab:: XML

      .. code-block:: xml

        <node xmlns="urn:TBD:params:xml:ns:yang:network-topology">
            <node-id>17830-sim-device</node-id>
            <netconf-node xmlns="urn:opendaylight:netconf-node-topology">
                <port>17830</port>
                <negotiated-ssh-transport-parameters>
                    <encryption-alg>chacha20-poly1305</encryption-alg>
                    <host-key-alg>rsa-sha2-512</host-key-alg>
                    <mac-alg>none</mac-alg>
                    <key-exchange-alg>sntrup761x25519-sha512</key-exchange-alg>
                </negotiated-ssh-transport-parameters>
                <session-id>1</session-id>
                <connection-status>connected</connection-status>
                <login-password-unencrypted>
                    <username>admin</username>
                    <password>admin</password>
                </login-password-unencrypted>
                <host>127.0.0.1</host>
            </netconf-node>
        </node>

   .. tab:: JSON

      .. code-block:: json

          {
              "network-topology:node": [
                  {
                      "node-id": "17830-sim-device",
                      "netconf-node-topology:netconf-node": {
                          "port": 17830,
                          "negotiated-ssh-transport-parameters": {
                              "encryption-alg": "chacha20-poly1305",
                              "host-key-alg": "rsa-sha2-512",
                              "mac-alg": "none",
                              "key-exchange-alg": "sntrup761x25519-sha512"
                          },
                          "session-id": 1,
                          "connection-status": "connected",
                          "login-password-unencrypted": {
                              "username": "admin",
                              "password": "admin"
                          },
                          "host": "127.0.0.1"
                      }
                  }
              ]
          }

.. note::

    mac-alg can end up being none. This means Authenticated Encryption with Associated Data (AEAD) is used,
    used encryption algorithm also ensures integrity and authenticity so there is no need to negotiate separate
    mac algorithm.

Northbound (NETCONF servers)
----------------------------

OpenDaylight provides 2 types of NETCONF servers:

-  **NETCONF server for config-subsystem (listening by default on port
   1830)**

   -  Serves as a default interface for config-subsystem and allows
      users to spawn/reconfigure/destroy modules (or applications) in
      OpenDaylight

-  **NETCONF server for MD-SAL (listening by default on port 2830)**

   -  Serves as an alternative interface for MD-SAL (besides RESTCONF)
      and allows users to read/write data from MD-SAL’s datastore and to
      invoke its rpcs (NETCONF notifications are not available in the
      Boron release of OpenDaylight)

.. note::

    The reason for having 2 NETCONF servers is that config-subsystem and
    MD-SAL are 2 different components of OpenDaylight and require
    different approaches for NETCONF message handling and data
    translation. These 2 components will probably merge in the future.

.. note::

    Since Nitrogen release, there has been performance regression in NETCONF
    servers accepting SSH connections. While opening a connection takes
    less than 10 seconds on Carbon, on Nitrogen time can increase up to
    60 seconds. Please see https://jira.opendaylight.org/browse/ODLPARENT-112

NETCONF server for config-subsystem
~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~

This NETCONF server is the primary interface for config-subsystem. It
allows the users to interact with config-subsystem in a standardized
NETCONF manner.

In terms of RFCs, these are supported:

-  `RFC-6241 <https://www.rfc-editor.org/rfc/rfc6241>`__

-  `RFC-5277 <https://www.rfc-editor.org/rfc/rfc5277>`__

-  `RFC-6470 <https://www.rfc-editor.org/rfc/rfc6470>`__

   -  (partially, only the schema-change notification is available in
      Boron release)

-  `RFC-6022 <https://www.rfc-editor.org/rfc/rfc6022>`__

For regular users it is recommended to use RESTCONF + the
controller-config loopback mountpoint instead of using pure NETCONF. How
to do that is specific for each component/module/application in
OpenDaylight and can be found in their dedicated user guides.

NETCONF server for MD-SAL
~~~~~~~~~~~~~~~~~~~~~~~~~

This NETCONF server is just a generic interface to MD-SAL in
OpenDaylight. It uses the standard MD-SAL APIs and serves as an
alternative to RESTCONF. It is fully model-driven and supports any data
and rpcs that are supported by MD-SAL.

In terms of RFCs, these are supported:

-  `RFC-6241 <https://www.rfc-editor.org/rfc/rfc6241>`__

-  `RFC-6022 <https://www.rfc-editor.org/rfc/rfc6022>`__

-  `RFC-7895 <https://www.rfc-editor.org/rfc/rfc7895>`__

Notifications over NETCONF are not supported in the Boron release.

.. tip::

    Install NETCONF northbound for MD-SAL by installing feature:
    ``odl-netconf-mdsal`` in karaf. Default binding port is **2830**.

Configuration
^^^^^^^^^^^^^

The default configuration can be found in file: *08-netconf-mdsal.xml*.
The file contains the configuration for all necessary dependencies and a
single SSH endpoint starting on port 2830. There is also a (by default
disabled) TCP endpoint. It is possible to start multiple endpoints at
the same time either in the initial configuration file or while
OpenDaylight is running.

The credentials for SSH endpoint can also be configured here, the
defaults are admin/admin. Credentials in the SSH endpoint are not yet
managed by the centralized AAA component and have to be configured
separately.

Verifying MD-SAL’s NETCONF server
^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

After the NETCONF server is available it can be examined by a command
line ssh tool:

::

    ssh admin@localhost -p 2830 -s netconf

The server will respond by sending its HELLO message and can be used as
a regular NETCONF server from then on.

Mounting the MD-SAL’s NETCONF server
^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

To perform this operation, just spawn a new netconf-connector as
described in `Spawning new NETCONF connectors`_. Just change the ip to
"127.0.0.1" port to "2830" and its name to "controller-mdsal".

Now the MD-SAL’s datastore can be read over RESTCONF via NETCONF by
invoking:

GET
http://localhost:8182/restconf/data/network-topology:network-topology/topology=topology-netconf/node=controller-mdsal/yang-ext:mount?content:nonconfig

.. note::

    This might not seem very useful, since MD-SAL can be accessed
    directly from RESTCONF or from Application code, but the same method
    can be used to mount and control other OpenDaylight instances by the
    "master OpenDaylight".

NETCONF stress/performance measuring tool
~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~

This is basically a NETCONF client that puts NETCONF servers under heavy
load of NETCONF RPCs and measures the time until a configurable amount
of them is processed.

RESTCONF stress-performance measuring tool
~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~

Very similar to NETCONF stress tool with the difference of using
RESTCONF protocol instead of NETCONF.

YANGLIB remote repository
-------------------------

There are scenarios in NETCONF deployment, that require for a centralized
YANG models repository. YANGLIB plugin provides such remote repository.

To start this plugin, you have to install odl-yanglib feature. Then you
have to configure YANGLIB either through RESTCONF or NETCONF. We will
show how to configure YANGLIB through RESTCONF.

YANGLIB configuration
~~~~~~~~~~~~~~~~~~~~~
YANGLIB configuration works through OSGi Configuration Admin interface, in the
``org.opendaylight.netconf.yanglib`` configuration PID. There are three tuneables you can
set:

* ``cache-folder``, which defaults to ``cache/schema``
* ``binding-address``, which defaults to ``localhost``
* ``binding-port``, which defaults to ``8181``

In order to change these settings, you can either modify the corresponding configuration
file, ``etc/org.opendaylight.netconf.yanglib.cfg``, for example:

::

    cache-folder = cache/newSchema
    binding-address = localhost
    binding-port = 8181

Or use Karaf CLI:

::

    opendaylight-user@root>config:edit org.opendaylight.netconf.yanglib
    opendaylight-user@root>config:property-set cache-folder cache/newSchema
    opendaylight-user@root>config:property-set binding-address localhost
    opendaylight-user@root>config:property-set binding-port 8181
    opendaylight-user@root>config:update

This YANGLIB takes all YANG sources from the configured sources folder and
for each generates URL in form:

::

    http://localhost:8181/yanglib/schemas/{modelName}/{revision}

On this URL will be hosted YANG source for particular module.

YANGLIB instance also writes this URL along with source identifier to
ietf-netconf-yang-library/modules-state/module list.

Netconf-connector with YANG library as fallback
~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~

There is an optional configuration in netconf-connector called
yang-library. You can specify YANG library to be plugged as additional
source provider into the mount's schema repository. Since YANGLIB
plugin is advertising provided modules through yang-library model, we
can use it in mount point's configuration as YANG library.  To do this,
we need to modify the configuration of netconf-connector by adding this
XML

::

    <yang-library xmlns="urn:opendaylight:netconf-node-topology">
      <yang-library-url xmlns="urn:opendaylight:netconf-node-topology">http://localhost:8182/restconf/data/ietf-yang-library:modules-state</yang-library-url>
      <username xmlns="urn:opendaylight:netconf-node-topology">admin</username>
      <password xmlns="urn:opendaylight:netconf-node-topology">admin</password>
    </yang-library>

This will register YANGLIB provided sources as a fallback schemas for
particular mount point.

Restconf northbound configuration
~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~
Restconf-nb configuration works through OSGi Configuration Admin interface, in the
``org.opendaylight.restconf.nb.rfc8040`` configuration PID. There are seven tuneables you can set:

* ``pretty-print``, which defaults to ``false``
* ``data-missing-is-404``, which defaults to ``false``
* ``maximum-fragment-length``, which defaults to ``0``
* ``heartbeat-interval``, which defaults to ``10000``
* ``restconf``, which defaults to ``rests``
* ``ping-executor-name-prefix``, which defaults to ``ping-executor``
* ``max-thread-count``, which defaults to ``1``

Netty endpoint related settings are also configurable:

* ``bind-address``, which defaults to ``0.0.0.0``
* ``bind-port``, which defaults to ``8182``
* ``api-root-path``, which defaults to ``restconf``
* ``boss-threads``, which defaults to ``0``
* ``worker-threads``, which defaults to ``0``
* ``http1-chunk-size``, which defaults to ``262144``
* ``group-threads``, which defaults to ``0``
* ``default-encoding``, which defaults to ``json``

Limits imposed on an inbound request are also configurable:

* ``http1-max-initial-line-length``, which defaults to ``8192``
* ``http1-max-header-size``, which defaults to ``16384``
* ``http1-max-request-chunk-size``, which defaults to ``8192``
* ``http-request-body-max-size``, which defaults to ``262144`` (256 KiB)

HTTP/2 and HTTP/3 related settings are also configurable:

* ``http2-max-frame-size``, which defaults to ``16384``
* ``http-write-buffer-low-watermark``, which defaults to ``32768``
* ``http-write-buffer-high-watermark``, which defaults to ``65536``
* ``http3-alt-svc-max-age``, which defaults to ``0`` without TLS and ``3600`` with TLS
* ``http3-initial-max-data``, which defaults to ``4194304``
* ``http3-initial-max-stream-data-bidirectional-remote``, which defaults to ``262144``
* ``http3-initial-max-streams-bidirectional``, which defaults to ``100``

Netty Tls transport configuration. Both certificate and private key are required in order to enable.

* ``tls-certificate``
* ``tls-private-key``


*pretty-print* — Control the default value of the odl-pretty-print query parameter.

*data-missing-is-404* — Control the HTTP status code reporting of conditions corresponding to "data-missing".
When this is set to true, the server will violate RFC8040 and report "404" instead of "409".

*maximum-fragment-length* — Maximum SSE fragment length in number of Unicode code units (characters)
(exceeded message length leads to fragmentation of messages)

*heartbeat-interval* — Interval in milliseconds between sending of ping control frames.

*restconf* — The value of RFC8040 restconf URI template, pointing to the root resource. Must not end with '/'.

*ping-executor-name-prefix* — Name of thread group Ping Executor will be run with.

*max-thread-count* — Number of threads Ping Executor will be run with.

*bind-address* — The address to bind to.

*bind-port* — The port to bind to.

*api-root-path* — RESTCONF API root path as an RFC3986 path-rootless string.

*boss-threads* — Number of Netty boss threads. 0 means the Netty default.

*worker-threads* — Number of Netty worker threads. 0 means the Netty default.

*http1-chunk-size* — Maximum number of response bytes buffered before switching to chunk streaming.

*group-threads* — Netty's thread limit. 0 means no limits.

*default-encoding* — Default encoding for outgoing messages. Expected values are 'xml' or 'json' (without quotes).

*http1-max-initial-line-length* — Maximum length in bytes of an inbound HTTP/1.1 request line. A longer request
line is rejected with '414 URI Too Long'. RFC9112 recommends supporting at least 8000 octets, so the default is
above Netty's own 4096.

*http1-max-header-size* — Maximum size in bytes of an inbound HTTP/1.1 header section. A larger one is rejected
with '431 Request Header Fields Too Large'. On HTTP/2 the same value is advertised as
SETTINGS_MAX_HEADER_LIST_SIZE and on HTTP/3 as SETTINGS_MAX_FIELD_SECTION_SIZE, both of which measure the
uncompressed field list rather than the octets on the wire.

*http1-max-request-chunk-size* — Maximum size in bytes of a single HTTP object emitted by the request decoder.
This bounds how much of a request body reaches the pipeline at a time; it does not limit the body itself. Note
this is the inbound counterpart of *http1-chunk-size*, which sizes outbound response chunks.

*http-request-body-max-size* — Maximum size in bytes of an aggregated request body. A larger request is rejected
with '413 Content Too Large'. Applies to HTTP/1.1, HTTP/2 and HTTP/3 alike.

On HTTP/2 and HTTP/3 this limit applies per stream: 100 concurrent streams at the default
256 KiB limit can retain 25 MiB of aggregated bodies per connection, plus overhead.
On HTTP/1.1 authenticated clients can queue an unbounded number of pipelined
requests, each retaining up to this body limit while an earlier request is in flight.
Bodies are aggregated before authentication. This per-request limit does not bound
total memory per connection; increasing it can increase retained memory.

*http2-max-frame-size* — Maximum HTTP/2 frame payload size in bytes this server is willing to accept from the client.
Valid values are 16384-16777215.

*http-write-buffer-low-watermark* — Netty channel write buffer low watermark in bytes.

*http-write-buffer-high-watermark* — Netty channel write buffer high watermark in bytes. Setting this value too high
defeats the backpressure mechanism and risks exhausting server RAM.

*http3-alt-svc-max-age* — HTTP/3 Alt-Svc max-age in seconds. The effective default is 0 when TLS is
not configured. As soon as TLS is configured, the default is 3600. Set to 0 to disable Alt-Svc
advertisement.

*http3-initial-max-data* — Initial HTTP/3 QUIC connection data limit in bytes.

*http3-initial-max-stream-data-bidirectional-remote* — Initial HTTP/3 QUIC stream data limit in bytes for
remotely-initiated bidirectional streams.

*http3-initial-max-streams-bidirectional* — Initial HTTP/3 maximum number of bidirectional streams.

*tls-certificate* — Path to the X509 certificate file in PEM format.

*tls-private-key* — Path to the private key file in PEM format.

In order to change these settings, you can either modify the corresponding configuration
file, ``org.opendaylight.restconf.nb.rfc8040.cfg``, for example:

::

    pretty-print=false
    data-missing-is-404=false
    maximum-fragment-length=0
    heartbeat-interval=10000
    restconf=rests
    ping-executor-name-prefix=ping-executor
    max-thread-count=1
    bind-address=0.0.0.0
    bind-port=8182
    api-root-path=restconf
    boss-threads=0
    worker-threads=0
    http1-chunk-size=262144
    group-threads=0
    default-encoding=json
    http1-max-initial-line-length=8192
    http1-max-header-size=16384
    http1-max-request-chunk-size=8192
    http-request-body-max-size=262144
    http2-max-frame-size=16384
    http-write-buffer-low-watermark=32768
    http-write-buffer-high-watermark=65536
    http3-alt-svc-max-age=0
    http3-initial-max-data=4194304
    http3-initial-max-stream-data-bidirectional-remote=262144
    http3-initial-max-streams-bidirectional=100
    tls-certificate=etc/tls/cert.pem
    tls-private-key=etc/tls/key.pem

Or use Karaf CLI:

::

    opendaylight-user@root>config:edit org.opendaylight.restconf.nb.rfc8040
    opendaylight-user@root>config:property-set pretty-print false
    opendaylight-user@root>config:property-set data-missing-is-404 false
    opendaylight-user@root>config:property-set maximum-fragment-length 0
    opendaylight-user@root>config:property-set heartbeat-interval 10000
    opendaylight-user@root>config:property-set restconf "rests"
    opendaylight-user@root>config:property-set ping-executor-name-prefix "ping-executor"
    opendaylight-user@root>config:property-set max-thread-count 1
    opendaylight-user@root>config:property-set bind-address "0.0.0.0"
    opendaylight-user@root>config:property-set bind-port 8182
    opendaylight-user@root>config:property-set api-root-path "restconf"
    opendaylight-user@root>config:property-set boss-threads 0
    opendaylight-user@root>config:property-set worker-threads 0
    opendaylight-user@root>config:property-set http1-chunk-size 262144
    opendaylight-user@root>config:property-set group-threads 0
    opendaylight-user@root>config:property-set default-encoding "json"
    opendaylight-user@root>config:property-set http1-max-initial-line-length 8192
    opendaylight-user@root>config:property-set http1-max-header-size 16384
    opendaylight-user@root>config:property-set http1-max-request-chunk-size 8192
    opendaylight-user@root>config:property-set http-request-body-max-size 262144
    opendaylight-user@root>config:property-set http2-max-frame-size 16384
    opendaylight-user@root>config:property-set http-write-buffer-low-watermark 32768
    opendaylight-user@root>config:property-set http-write-buffer-high-watermark 65536
    opendaylight-user@root>config:property-set http3-alt-svc-max-age 0
    opendaylight-user@root>config:property-set http3-initial-max-data 4194304
    opendaylight-user@root>config:property-set http3-initial-max-stream-data-bidirectional-remote 262144
    opendaylight-user@root>config:property-set http3-initial-max-streams-bidirectional 100
    opendaylight-user@root>config:property-set tls-certificate "etc/tls/cert.pem"
    opendaylight-user@root>config:property-set tls-private-key "etc/tls/key.pem"
    opendaylight-user@root>config:update

NETCONF Call Home
-----------------

Call Home Installation
~~~~~~~~~~~~~~~~~~~~~~

ODL Call-Home server is installed in Karaf by installing karaf feature
``odl-netconf-callhome-ssh``. RESTCONF feature is recommended for
configuring Call Home & testing its functionality.

::

  feature:install odl-netconf-callhome-ssh


.. note::

    In order to test Call Home functionality we recommend Netopeer or
    Netopeer2. See `Netopeer Call Home <https://github.com/CESNET/netopeer/wiki/CallHome>`__
    or `Netopeer2 <https://github.com/CESNET/netopeer2>`__ to learn how to
    enable call-home on Netopeer.

Northbound Call-Home API
~~~~~~~~~~~~~~~~~~~~~~~~

The northbound Call Home API is used for administering the Call-Home Server. The
following describes this configuration.

Global Configuration
^^^^^^^^^^^^^^^^^^^^

.. important::
  The global configuration is not a part of the `RFC 8071
  <https://www.rfc-editor.org/rfc/rfc8071>`__ and, therefore, subject to change.

Configuring global credentials
''''''''''''''''''''''''''''''

The ODL Call-Home server allows user to configure global credentials, which will be
used for devices connecting over SSH transport protocol that do not have
device-specific credentials configured.

This is done by creating
``/odl-netconf-callhome-server:netconf-callhome-server/global/credentials``
with username and passwords specified.

*Configuring global username & passwords to try*

.. code-block::

    PUT /restconf/data/odl-netconf-callhome-server:netconf-callhome-server/global/credentials
    Content-Type: application/json
    Accept: application/json

.. code-block:: json

    {
      "credentials":
      {
        "username": "example",
        "passwords": [ "first-password-to-try", "second-password-to-try" ]
      }
    }

Configuring to accept any ssh server key using global credentials
'''''''''''''''''''''''''''''''''''''''''''''''''''''''''''''''''

By default Netconf Call-Home Server accepts only incoming connections
from allowed devices
``/odl-netconf-callhome-server:netconf-callhome-server/allowed-devices``,
if user desires to allow all incoming connections, it is possible to set
``accept-all-ssh-keys`` to ``true`` in
``/odl-netconf-callhome-server:netconf-callhome-server/global``.

The name of these devices in ``netconf-topology`` will be in format
``ip-address:port``. For naming devices see Device-Specific
Configuration.

*Allowing unknown devices to connect*

This is a debug feature and should not be used in production. Besides being an obvious
security issue, this also causes the Call-Home Server to drastically increase its output
to the log.

.. code-block::

    PUT /restconf/data/odl-netconf-callhome-server:netconf-callhome-server/global/accept-all-ssh-keys
    Content-Type: application/json
    Accept: application/json

.. code-block:: json

    {
        "accept-all-ssh-keys": "true"
    }

Device-Specific Configuration
^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

Netconf Call Home server supports both of the secure transports used
by the Network Configuration Protocol (NETCONF) - Secure Shell (SSH),
and Transport Layer Security (TLS).

Configure device to connect over SSH protocol
^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

Netconf Call Home Server uses device provided SSH server key (host key)
to identify device. The pairing of name and server key is configured in
``/odl-netconf-callhome-server:netconf-callhome-server/allowed-devices``.
This list is colloquially called a allowlist.

If the Call-Home Server finds the SSH host key in the allowlist, it continues
to negotiate a NETCONF connection over an SSH session. If the SSH host key is
not found, the connection between the Call Home server and the device is dropped
immediately. In either case, the device that connects to the Call home server
leaves a record of its presence in the operational store.

Configuring Device with Device-specific Credentials
'''''''''''''''''''''''''''''''''''''''''''''''''''

Adding specific device to the allowed list is done by creating
``/odl-netconf-callhome-server:netconf-callhome-server/allowed-devices/device={device}``
with device-id and connection parameters inside the ssh-client-params container.

*Configuring Device with Credentials*

.. code-block::

    PUT /restconf/data/odl-netconf-callhome-server:netconf-callhome-server/allowed-devices/device=example
    Content-Type: application/json
    Accept: application/json

.. code-block:: json

    {
      "device": {
        "unique-id": "example",
        "ssh-client-params": {
          "credentials": {
            "username": "example",
            "passwords": [ "password" ]
          },
          "host-key": "AAAAB3NzaC1yc2EAAAADAQABAAABAQDHoH1jMjltOJnCt999uaSfc48ySutaD3ISJ9fSECe1Spdq9o9mxj0kBTTTq+2V8hPspuW75DNgN+V/rgJeoUewWwCAasRx9X4eTcRrJrwOQKzb5Fk+UKgQmenZ5uhLAefi2qXX/agFCtZi99vw+jHXZStfHm9TZCAf2zi+HIBzoVksSNJD0VvPo66EAvLn5qKWQD4AdpQQbKqXRf5/W8diPySbYdvOP2/7HFhDukW8yV/7ZtcywFUIu3gdXsrzwMnTqnATSLPPuckoi0V2jd8dQvEcu1DY+rRqmqu0tEkFBurlRZDf1yhNzq5xWY3OXcjgDGN+RxwuWQK3cRimcosH"
        }
      }
    }

Configuring Device with Global Credentials
'''''''''''''''''''''''''''''''''''''''''''''''''''

It is possible to omit ``username`` and ``password`` for ssh-client-params,
in such case values from global credentials will be used.

*Example of configuring device*

.. code-block::

    PUT /restconf/data/odl-netconf-callhome-server:netconf-callhome-server/allowed-devices/device=example
    Content-Type: application/json
    Accept: application/json

.. code-block:: json

    {
      "device": {
        "unique-id": "example",
        "ssh-client-params": {
          "host-key": "AAAAB3NzaC1yc2EAAAADAQABAAABAQDHoH1jMjltOJnCt999uaSfc48ySutaD3ISJ9fSECe1Spdq9o9mxj0kBTTTq+2V8hPspuW75DNgN+V/rgJeoUewWwCAasRx9X4eTcRrJrwOQKzb5Fk+UKgQmenZ5uhLAefi2qXX/agFCtZi99vw+jHXZStfHm9TZCAf2zi+HIBzoVksSNJD0VvPo66EAvLn5qKWQD4AdpQQbKqXRf5/W8diPySbYdvOP2/7HFhDukW8yV/7ZtcywFUIu3gdXsrzwMnTqnATSLPPuckoi0V2jd8dQvEcu1DY+rRqmqu0tEkFBurlRZDf1yhNzq5xWY3OXcjgDGN+RxwuWQK3cRimcosH"
        }
      }
    }

Deprecated configuration models for devices accessed with SSH protocol
''''''''''''''''''''''''''''''''''''''''''''''''''''''''''''''''''''''

With `RFC 8071 <https://www.rfc-editor.org/rfc/rfc8071>`__ alignment and adding
support for TLS transport following configuration models have been marked
deprecated.

Configuring Device with Global Credentials
'''''''''''''''''''''''''''''''''''''''''''''''''''

*Example of configuring device*

.. code-block::

    PUT /restconf/data/odl-netconf-callhome-server:netconf-callhome-server/allowed-devices/device=example
    Content-Type: application/json
    Accept: application/json

.. code-block:: json

    {
      "device": {
        "unique-id": "example",
        "ssh-host-key": "AAAAB3NzaC1yc2EAAAADAQABAAABAQDHoH1jMjltOJnCt999uaSfc48ySutaD3ISJ9fSECe1Spdq9o9mxj0kBTTTq+2V8hPspuW75DNgN+V/rgJeoUewWwCAasRx9X4eTcRrJrwOQKzb5Fk+UKgQmenZ5uhLAefi2qXX/agFCtZi99vw+jHXZStfHm9TZCAf2zi+HIBzoVksSNJD0VvPo66EAvLn5qKWQD4AdpQQbKqXRf5/W8diPySbYdvOP2/7HFhDukW8yV/7ZtcywFUIu3gdXsrzwMnTqnATSLPPuckoi0V2jd8dQvEcu1DY+rRqmqu0tEkFBurlRZDf1yhNzq5xWY3OXcjgDGN+RxwuWQK3cRimcosH"
      }
    }

Configuring Device with Device-specific Credentials
'''''''''''''''''''''''''''''''''''''''''''''''''''

Call Home Server also allows the configuration of credentials per device basis.
This is done by introducing ``credentials`` container into the
device-specific configuration. Format is same as in global credentials.

*Configuring Device with Credentials*

.. code-block::

    PUT /restconf/data/odl-netconf-callhome-server:netconf-callhome-server/allowed-devices/device=example
    Content-Type: application/json
    Accept: application/json

.. code-block:: json

    {
      "device": {
        "unique-id": "example",
        "credentials": {
          "username": "example",
          "passwords": [ "password" ]
        },
        "ssh-host-key": "AAAAB3NzaC1yc2EAAAADAQABAAABAQDHoH1jMjltOJnCt999uaSfc48ySutaD3ISJ9fSECe1Spdq9o9mxj0kBTTTq+2V8hPspuW75DNgN+V/rgJeoUewWwCAasRx9X4eTcRrJrwOQKzb5Fk+UKgQmenZ5uhLAefi2qXX/agFCtZi99vw+jHXZStfHm9TZCAf2zi+HIBzoVksSNJD0VvPo66EAvLn5qKWQD4AdpQQbKqXRf5/W8diPySbYdvOP2/7HFhDukW8yV/7ZtcywFUIu3gdXsrzwMnTqnATSLPPuckoi0V2jd8dQvEcu1DY+rRqmqu0tEkFBurlRZDf1yhNzq5xWY3OXcjgDGN+RxwuWQK3cRimcosH"
      }
    }

Configure device to connect over TLS protocol
^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

Netconf Call Home Server allows devices to use TLS transport protocol to
establish a connection towards the NETCONF device. This communication
requires proper setup to make two-way TLS authentication possible for client
and server.

The initial step is to configure certificates and keys for two-way TLS by
storing them within the netconf-keystore. How to configure keystore is described
in the `Netconf-keystore configuration`_ section.

In a second step, it is required to create an allowed device associated with
a server certificate and client key. The server certificate will be used to
identify and pin the NETCONF device during SSL handshake and should be unique
among the allowed devices.

*Add device configuration for TLS protocol to allowed devices list*

.. code-block::

    PUT /restconf/data/odl-netconf-callhome-server:netconf-callhome-server/allowed-devices/device=example-device
    Content-Type: application/json
    Accept: application/json

.. code-block:: json

  {
    "device": {
      "unique-id": "example-device",
      "tls-client-params": {
        "key-id": "example-client-key-id",
        "certificate-id": "example-server-certificate"
      }
    }
  }

Operational Status
^^^^^^^^^^^^^^^^^^

Once an entry is made on the config side of "allowed-devices", the Call-Home Server will
populate a corresponding operational device that is the same as the config device but
has an additional status. By default, this status is *DISCONNECTED*. Once a device calls
home, this status will change to one of:

*CONNECTED* — The device is currently connected and the NETCONF mount is available for network
management.

*FAILED_AUTH_FAILURE* — The last attempted connection was unsuccessful because the Call-Home
Server was unable to provide the acceptable credentials of the device. The device is also
disconnected and not available for network management.

*FAILED_NOT_ALLOWED* — The last attempted connection was unsuccessful because the device was
not recognized as an acceptable device. The device is also disconnected and not available for
network management.

*FAILED* — The last attempted connection was unsuccessful for a reason other than not
allowed to connect or incorrect client credentials. The device is also disconnected and not
available for network management.

*DISCONNECTED* — The device is currently disconnected.

Rogue Devices
'''''''''''''

Devices that are not on the allowlist might try to connect to the Call-Home Server. In
these cases, the server will keep a record by instantiating an operational device. There
will be no corresponding config device for these rogues. They can be identified readily
because their device id, rather than being user-supplied, will be of the form
"address:port". Note that if a device calls back multiple times, there will only be
a single operational entry (even if the port changes); these devices are recognized by
their unique host key.

Disconnecting a Call Home Device
^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

The method to disconnect a device depends on how it was initially authorized to connect.

Disconnecting an explicitly allowed device
''''''''''''''''''''''''''''''''''''''''''

If the device was explicitly added to the ``allowed-devices`` configurational datastore using
its credentials or host key, you can disconnect it by sending a ``DELETE`` request to that exact
configuration node.

This action removes the device from the allowed list and actively severs the underlying TCP/SSH
connection, which will also remove the device from the operational ``network-topology`` tree.

.. code-block:: text

    DELETE /restconf/data/odl-netconf-callhome-server:netconf-callhome-server/allowed-devices/device={unique-id}
    Accept: application/json

Disconnecting a device when "accept-all-ssh-keys" is enabled
''''''''''''''''''''''''''''''''''''''''''''''''''''''''''''

If the global ``accept-all-ssh-keys`` parameter is set to ``true``, devices are authorized
dynamically and are only populated in the **operational** datastore. Because they do not exist in
the **configurational** datastore, a standard ``DELETE`` request will not trigger the disconnect
logic.

Since there is no direct API to disconnect dynamically accepted devices, you can use a workaround
to bridge the datastore gap: temporarily add the device to the configurational datastore, and then
send a delete request.

**Step 1: Register the active device in the configurational datastore**

Send a ``PUT`` request using the exact ``unique-id`` of the currently connected device.

.. code-block:: text

    PUT /restconf/data/odl-netconf-callhome-server:netconf-callhome-server/allowed-devices/device={unique-id}
    Content-Type: application/json
    Accept: application/json

.. code-block:: json

    {
      "device": {
        "unique-id": "{unique-id}",
        "ssh-client-params": {
          "host-key": "{device-host-key}"
        }
      }
    }

**Step 2: Delete the device configuration as for explicitly allowed device**

Now that the device exists in the configurational datastore, you can safely send the ``DELETE``
request. This triggers the Call Home server to drop the active socket and clean up the operational
topology.

.. code-block:: text

    DELETE /restconf/data/odl-netconf-callhome-server:netconf-callhome-server/allowed-devices/device={unique-id}
    Accept: application/json

.. note::

    Dropping the connection from the ODL side doesn't stop the device from retrying call home.
    After following this example, the device will reconnect on a different port.
    This forced disconnect is useful when applying configuration changes, such as setting the
    ``accept-all-ssh-keys`` parameter to ``false`` or removing allowed credentials.

Southbound Call-Home API
~~~~~~~~~~~~~~~~~~~~~~~~

The Call-Home Server listens for incoming TCP connections and assumes that the other side of
the connection is a device calling home via a NETCONF connection with SSH for
management. The server uses port 4334 by default and this can be configured via a
blueprint configuration file.

The device **must** initiate the connection and the server will not try to re-establish the
connection in case of a drop. By requirement, the server cannot assume it has connectivity
to the device due to NAT or firewalls among others.

Reading data with selected fields
---------------------------------

Overview
~~~~~~~~

If user would like to read only selected fields from a NETCONF device, it is possible to use
the fields query parameter that is described by RFC-8040. RESTCONF parses content of query
parameter into format that is accepted by NETCONF subtree filtering - filtering of data is done
on NETCONF server, not on NETCONF client side. This approach optimizes network traffic load,
because data in which user doesn't have interest, is not transferred over network.

Next advantages:

* using single RESTCONF request and single NETCONF RPC for reading multiple subtrees
* possibility to read only selected fields under list node across multiple hierarchies
  (it cannot be done without proper selection API)

.. note::

  More information about fields query parameter: `RFC 8071 <https://www.rfc-editor.org/rfc/rfc8040#section-4.8.3>`__

Preparation of data
~~~~~~~~~~~~~~~~~~~

For demonstration, we will define next YANG model:

::

    module test-module {
        yang-version 1.1;
        namespace "urn:opendaylight:test-module";
        prefix "tm";
        revision "2023-02-16";

        container root {
            container simple-root {
                leaf leaf-a {
                    type string;
                }
                leaf leaf-b {
                    type string;
                }
                leaf-list ll {
                    type string;
                }
                container nested {
                    leaf sample-x {
                        type boolean;
                    }
                    leaf sample-y {
                        type boolean;
                    }
                }
            }

            container list-root {
                leaf branch-ab {
                    type int32;
                }
                list top-list {
                    key "key-1 key-2";
                    ordered-by user;
                    leaf key-1 {
                        type string;
                    }
                    leaf key-2 {
                        type string;
                    }
                    container next-data {
                        leaf switch-1 {
                            type empty;
                        }
                        leaf switch-2 {
                            type empty;
                        }
                    }
                    list nested-list {
                        key "identifier";
                        leaf identifier {
                            type string;
                        }
                        leaf foo {
                            type int32;
                        }
                    }
                }
            }
        }
    }

Follow the :doc:`testtool` instructions to save this schema and run it with testtool.

Mounting NETCONF device that runs on NETCONF testtool:

.. code-block:: bash

  curl --location --request PUT 'http://127.0.0.1:8182/restconf/data/network-topology:network-topology/topology=topology-netconf/node=testtool' \
  --header 'Authorization: Basic YWRtaW46YWRtaW4=' \
  --header 'Content-Type: application/json' \
  --data-raw '{
      "node": [
          {
              "node-id": "testtool",
              "netconf-node":{
                  "netconf-node-topology:host": "127.0.0.1",
                  "netconf-node-topology:port": 17830,
                  "netconf-node-topology:keepalive-delay": 100,
                  "netconf-node-topology:tcp-only": false,
                  "netconf-node-topology:login-password-unencrypted": {
                      "netconf-node-topology:username": "admin",
                      "netconf-node-topology:password": "admin"
                  }
              }
          }
      ]
  }'

Setting initial configuration on NETCONF device:

.. code-block:: bash

  curl --location --request PUT 'http://127.0.0.1:8182/restconf/data/network-topology:network-topology/topology=topology-netconf/node=testtool/yang-ext:mount/test-module:root' \
  --header 'Authorization: Basic YWRtaW46YWRtaW4=' \
  --header 'Content-Type: application/json' \
  --data-raw '{
      "root": {
          "simple-root": {
              "leaf-a": "asddhg",
              "leaf-b": "ffffff",
              "ll": [
                  "str1",
                  "str2",
                  "str3"
              ],
              "nested": {
                  "sample-x": true,
                  "sample-y": false
              }
          },
          "list-root": {
              "branch-ab": 5,
              "top-list": [
                  {
                      "key-1": "ka",
                      "key-2": "kb",
                      "next-data": {
                          "switch-1": [
                              null
                          ],
                          "switch-2": [
                              null
                          ]
                      },
                      "nested-list": [
                          {
                              "identifier": "f1",
                              "foo": 1
                          },
                          {
                              "identifier": "f2",
                              "foo": 10
                          },
                          {
                              "identifier": "f3",
                              "foo": 20
                          }
                      ]
                  },
                  {
                      "key-1": "kb",
                      "key-2": "ka",
                      "next-data": {
                          "switch-1": [
                              null
                          ]
                      },
                      "nested-list": [
                          {
                              "identifier": "e1",
                              "foo": 1
                          },
                          {
                              "identifier": "e2",
                              "foo": 2
                          },
                          {
                              "identifier": "e3",
                              "foo": 3
                          }
                      ]
                  },
                  {
                      "key-1": "kc",
                      "key-2": "ke",
                      "next-data": {
                          "switch-2": [
                              null
                          ]
                      },
                      "nested-list": [
                          {
                              "identifier": "q1",
                              "foo": 13
                          },
                          {
                              "identifier": "q2",
                              "foo": 14
                          },
                          {
                              "identifier": "q3",
                              "foo": 15
                          }
                      ]
                  }
              ]
          }
      }
  }'

Examples
--------

1. Reading whole leaf-list 'll' and leaf 'nested/sample-x' under 'simple-root' container.

RESTCONF request:

.. code-block:: bash

    curl --location --request GET 'http://localhost:8182/restconf/data/network-topology:network-topology/topology=topology-netconf/node=testtool/yang-ext:mount/test-module:root/simple-root?content=config&fields=ll;nested/sample-x' \
    --header 'Authorization: Basic YWRtaW46YWRtaW4=' \
    --header 'Cookie: JSESSIONID=node01h4w82eorc1k61866b71qjgj503.node0'

Generated NETCONF RPC request:

.. code-block:: xml

    <rpc message-id="m-18" xmlns="urn:ietf:params:xml:ns:netconf:base:1.0">
        <get-config>
            <source>
                <running/>
            </source>
            <filter xmlns:ns0="urn:ietf:params:xml:ns:netconf:base:1.0" ns0:type="subtree">
                <root xmlns="urn:ietf:params:xml:ns:yang:test-model">
                    <simple-root>
                        <ll/>
                        <nested>
                            <sample-x/>
                        </nested>
                    </simple-root>
                </root>
            </filter>
        </get-config>
    </rpc>

.. note::

    Using fields query parameter it is also possible to read whole leaf-list or list without
    necessity to specify value / key predicate (without reading parent entity). Such scenario
    is not permitted in RFC-8040 paths alone - fields query parameter can be used as
    workaround for this case.

RESTCONF response:

.. code-block:: json

    {
        "test-module:simple-root": {
            "ll": [
                "str3",
                "str1",
                "str2"
            ],
            "nested": {
                "sample-x": true
            }
        }
    }

2. Reading all identifiers of 'nested-list' under all elements of 'top-list'.

RESTCONF request:

.. code-block:: bash

    curl --location --request GET 'http://localhost:8182/restconf/data/network-topology:network-topology/topology=topology-netconf/node=testtool/yang-ext:mount/test-module:root/list-root?content=config&fields=top-list(nested-list/identifier)' \
    --header 'Authorization: Basic YWRtaW46YWRtaW4=' \
    --header 'Cookie: JSESSIONID=node01h4w82eorc1k61866b71qjgj503.node0'

Generated NETCONF RPC request:

.. code-block:: xml

    <rpc message-id="m-27" xmlns="urn:ietf:params:xml:ns:netconf:base:1.0">
        <get-config>
            <source>
                <running/>
            </source>
            <filter xmlns:ns0="urn:ietf:params:xml:ns:netconf:base:1.0" ns0:type="subtree">
                <root xmlns="urn:ietf:params:xml:ns:yang:test-model">
                    <list-root>
                        <top-list>
                            <nested-list>
                                <identifier/>
                            </nested-list>
                            <key-1/>
                            <key-2/>
                        </top-list>
                    </list-root>
                </root>
            </filter>
        </get-config>
    </rpc>

.. note::

    NETCONF client automatically fetches values of list keys since they are required for correct
    deserialization of NETCONF response and at the end serialization of response to RESTCONF
    response (JSON/XML).

RESTCONF response:

.. code-block:: json

    {
        "test-module:list-root": {
            "top-list": [
                {
                    "key-1": "ka",
                    "key-2": "kb",
                    "nested-list": [
                        {
                            "identifier": "f3"
                        },
                        {
                            "identifier": "f2"
                        },
                        {
                            "identifier": "f1"
                        }
                    ]
                },
                {
                    "key-1": "kb",
                    "key-2": "ka",
                    "nested-list": [
                        {
                            "identifier": "e3"
                        },
                        {
                            "identifier": "e2"
                        },
                        {
                            "identifier": "e1"
                        }
                    ]
                },
                {
                    "key-1": "kc",
                    "key-2": "ke",
                    "nested-list": [
                        {
                            "identifier": "q3"
                        },
                        {
                            "identifier": "q2"
                        },
                        {
                            "identifier": "q1"
                        }
                    ]
                }
            ]
        }
    }

3. Reading value of leaf 'branch-ab' and all values of leaves 'switch-1' that are placed
   under 'top-list' list elements.

RESTCONF request:

.. code-block:: bash

    curl --location --request GET 'http://localhost:8182/restconf/data/network-topology:network-topology/topology=topology-netconf/node=testtool/yang-ext:mount/test-module:root/list-root?content=config&fields=branch-ab;top-list/next-data/switch-1' \
    --header 'Authorization: Basic YWRtaW46YWRtaW4=' \
    --header 'Cookie: JSESSIONID=node01jx6o5thwae9t1ft7c2zau5zbz4.node0'

Generated NETCONF RPC request:

.. code-block:: xml

    <rpc message-id="m-42" xmlns="urn:ietf:params:xml:ns:netconf:base:1.0">
        <get-config>
            <source>
                <running/>
            </source>
            <filter xmlns:ns0="urn:ietf:params:xml:ns:netconf:base:1.0" ns0:type="subtree">
                <root xmlns="urn:ietf:params:xml:ns:yang:test-model">
                    <list-root>
                        <branch-ab/>
                        <top-list>
                            <next-data>
                                <switch-1/>
                            </next-data>
                            <key-1/>
                            <key-2/>
                        </top-list>
                    </list-root>
                </root>
            </filter>
        </get-config>
    </rpc>

RESTCONF response:

.. code-block:: json

    {
        "test-module:list-root": {
            "branch-ab": 5,
            "top-list": [
                {
                    "key-1": "ka",
                    "key-2": "kb",
                    "next-data": {
                        "switch-1": [
                            null
                        ]
                    }
                },
                {
                    "key-1": "kb",
                    "key-2": "ka",
                    "next-data": {
                        "switch-1": [
                            null
                        ]
                    }
                },
                {
                    "key-1": "kc",
                    "key-2": "ke"
                }
            ]
        }
    }

Reading module source
---------------------

Overview
~~~~~~~~

If user would like to read module source from a Controller or NETCONF device, it is possible to use
the subpath "modules". Revision of the module is optional, so it is passed as a query parameter. There is
also a possibility to read modules in yang format or in yin format.

*Read module source from controller*

.. code-block::

    GET
    /restconf/modules/{module-name}?revision={revision}
    Accept: application/yang or application/yin+xml

*Read mounted module source from device*

.. code-block::

    GET
    /restconf/modules/network-topology:network-topology/topology=topology-netconf/node={node-id}/yang-ext:mount/{module-name}?revision={revision}
    Accept: application/yang or application/yin+xml

RESTCONF OpenAPI
----------------

Overview
~~~~~~~~

The OpenAPI provides full API for configurational data which can be edited (by POST, PUT, PATCH and DELETE).
For operational data we only provide GET API. For the majority of requests you can see only config data in examples.
That’s because we can show only one example per request. The exception when you can see operational data in an
example is when data are representing an operational (config false) container with no config data in it.


Using the OpenAPI Explorer through HTTP
~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~

1. Install OpenApi into Karaf by installing karaf feature:

::

    $ feature:install odl-restconf-openapi

   This installs OpenAPI support for the Netty-based RESTCONF endpoint. Use
   ``odl-restconf-openapi-jaxrs`` only when you intentionally run the deprecated JAX-RS stack.

2.  Navigate to OpenAPI in your web browser which is available at URLs:

-  http://localhost:8182/openapi/explorer/index.html for general overview

-  http://localhost:8182/openapi/api/v3/single for JSON data

.. note::

    In the URL links for OpenAPI, change *localhost* to the IP/Host name of your actual server.

3.  Enter the username and password.
    By default the credentials are  *admin/admin*.

4.  Select any model to try out.

5.  Select any available request to try out.

6.  Click on the **Try it out** button.

7.  Provide any required parameters or edit request body.

8.  Click the **Execute** button.

9.  You can see responses to the given request.


OpenAPI Explorer can also be used for connected device. How to connect a device can be found :ref:`here <netconf-connector>`.

OpenAPI URLs in that case would look like this:

-  `http://localhost:8182/openapi/explorer/index.html?urls.primaryName=17830-sim-device resources - RestConf RFC 8040 <http://localhost:8182/openapi/explorer/index.html?urls.primaryName=17830-sim-device%20resources%20-%20RestConf%20RFC%208040>`_ for device overview

-  http://localhost:8182/openapi/api/v3/mounts/1 for JSON data

-  `http://localhost:8182/openapi/api/v3/mounts/1/toaster?revision=2009-11-20 <http://localhost:8182/openapi/api/v3/mounts/1/toaster?revision=2009-11-20>`__ JSON data for given model

-  `http://localhost:8182/openapi/api/v3/mounts/1/definition-test <http://localhost:8182/openapi/api/v3/mounts/1/definition-test>`__ JSON data for given model without revision

.. note::

    The URL links for OpenAPI are made for device with name *17830-sim-device* and model toaster
    with *2009-11-20* revision and need to be changed accordingly to connected device.


Enabling OAuth2/OIDC Authorization
~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~~

The OpenAPI Explorer supports the OAuth2 ``authorizationCode`` flow with PKCE (Proof Key for Code
Exchange). When configured, an **Authorize** button appears in the Swagger UI, allowing users to
obtain an access token directly from the identity provider (IdP) and have it injected automatically
into every **Try it out** request. The examples below use `Keycloak <https://www.keycloak.org/>`_
as the IdP.

Prerequisites
^^^^^^^^^^^^^

- A running Keycloak instance (or any other OIDC-compliant identity provider).
- The OpenAPI feature installed (``odl-restconf-openapi-jaxrs``).
- Currently OAuth2 works with legacy JAXRS RESTCONF endpoint only.

Configuring ODL
^^^^^^^^^^^^^^^

Set the two OAuth2 URL properties in the OSGi configuration PID
``org.opendaylight.restconf.nb.rfc8040.oauth2``. The simplest way is to create (or edit) the
corresponding ``.cfg`` file in Karaf's ``etc/`` directory::

    # etc/org.opendaylight.restconf.nb.rfc8040.oauth2.cfg
    oauth2-authorization-url = https://<keycloak-host>/realms/<realm>/protocol/openid-connect/auth
    oauth2-token-url         = https://<keycloak-host>/realms/<realm>/protocol/openid-connect/token
    oauth2-refresh-url       = https://<keycloak-host>/realms/<realm>/protocol/openid-connect/token

.. note::

    When authorization or token URL property is left empty (the default), the OAuth2 security scheme is omitted from
    the generated OpenAPI document and only HTTP Basic authentication is offered.
    Refresh token URL is not mandatory.

After the configuration is applied, restart or reload the ``odl-restconf-openapi-jaxrs`` feature for the
change to take effect.

Using the Authorize Button
^^^^^^^^^^^^^^^^^^^^^^^^^^

1. Open the OpenAPI Explorer:
   ``http://<odl-host>:8181/openapi/explorer/index.html``

2. Click the **Authorize** button at the top of the page.

3. In the dialog, expand the **oauth2** scheme and click **Authorize**. The browser will redirect
   to the Keycloak login page.

4. Log in with your Keycloak credentials. After a successful login, Keycloak redirects back to
   the Swagger UI via the registered redirect URI.

5. The access token is now stored in the browser session. All subsequent **Try it out** requests
   will include an ``Authorization: Bearer <token>`` header automatically.

Note on oauth2-proxy
^^^^^^^^^^^^^^^^^^^^

When the ODL instance is placed behind `oauth2-proxy <https://oauth2-proxy.github.io/oauth2-proxy/>`_,
the proxy handles token acquisition and transparent refresh on behalf of all downstream requests.
In that deployment model the **Authorize** button is not required — the proxy injects the token
before the request reaches ODL. The OAuth2 security scheme in the generated OpenAPI document
remains useful as machine-readable documentation of the expected authorization mechanism.

If a user leaves the Swagger UI open for more than Token Expiration Time and the JWT expires, **Try it out**
requests will begin returning ``401 Unauthorized``. Without the integrated OAuth2 flow described
above, the only recovery is to manually reload the entire browser page, which causes oauth2-proxy
to redirect back to Keycloak and issue a new session. While functional, this provides a poor user
experience because the user loses their place in the documentation. Enabling the OAuth2 scheme in
the OpenAPI Explorer allows the user to re-authorize in place by clicking the **Authorize** button
again, without a full page reload.
