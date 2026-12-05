# Console web

The presence endpoint sends server-sent events to the page and tenant associated with each connection. Event writes are serialized per connection. When a stream times out, the server retires it before completing the servlet request, so a pending broadcast skips the expired connection.
