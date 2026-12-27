"""Accept TCP connections and never answer. Used once to trip the model timeout."""

import socket

server = socket.socket()
server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
server.bind(("127.0.0.1", 8765))
server.listen(8)
print("listening 8765", flush=True)
held = []
while True:
    held.append(server.accept()[0])
