# Joget

**Joget** is a next generation **open source no-code / low-code application platform** for faster, simpler digital transformation (DX).

Joget combines the best of **rapid application development**, **business process automation** and **workflow management** in a simple, flexible and open platform. Business and technical teams can collaborate to rapidly build full-fledged enterprise applications visually, anywhere, anytime.

- Web-based visual approach empowers non-coders to build and maintain apps anytime, anywhere
- Reduces time to market, from months to weeks or days
- Apps built are mobile ready, cloud ready
- APIs for integration and plugin architecture for extensibility
- "App Store" for enterprise apps – Joget Marketplace


## Licensing

- Joget Community Edition (CE) is licensed under the [GNU General Public License version 3](https://opensource.org/licenses/gpl-3.0).  
- Joget Professional Edition (PE), Enterprise Edition (EE) and Large Enterprise Edition (LEE) are licensed under a [commercial EULA](https://www.joget.org/product/enterprise-eula).


## Getting Started

One of the key principles of the Joget platform is its flexibility. Many deployments options are available: 
On-Premise, On-Demand Cloud, Docker, Kubernetes, Cloud Foundry, Certified OpenShift Operator, Red Hat Marketplace, Google Workspace Marketplace, AWS Marketplace, Azure Marketplace, Google Cloud Marketplace.

- [Get Started with Joget](https://www.joget.org/get-started)


## Resources

- [Community Q&A](https://answers.joget.org) - Ask questions, get answers, and help others.
- [Knowledge Base](https://community.joget.org) - User and developer reference, samples and other documentation.
- [Video Tutorials](https://www.joget.org/tutorials) - Quick overview and build your first app.
- [Joget Academy](https://academy.joget.org) - Self-paced online learning and certification.
- [Joget Marketplace](https://marketplace.joget.org) - Download ready made apps, plugins, templates and more.
- [Language Translations](https://translate.joget.org) - Translations for more than 20 languages.
- [Events](https://www.joget.com/events) - Upcoming and past Joget events & webinars.
- [Press](https://www.joget.com/press) - Joget press releases.
- [Reviews](https://www.joget.com/reviews) - Joget reviews and customer testimonials.

Follow us for the latest news and updates

- [Twitter](https://www.twitter.com/jogetworkflow)
- [LinkedIn](https://www.linkedin.com/company/joget)
- [Facebook](https://www.facebook.com/jogetworkflow)
- [YouTube](https://www.youtube.com/jogetworkflow)


## Building from Source

To build from source, please refer to [Build Source Code](https://kb.joget.org/jw/web/userview/jdocs/docs/DX9/joget-open-source).


## Configuration Notes

### Inlining images as Base64 (`img2base64`, wflow-commons `StringUtil.imageToBase64`)

The `img2base64` escape format of hash variables (for example `#form.table.field?img2base64#`)
replaces each `<img src="...">` that points inside this webapp with a `data:` URI. The image is
fetched by the server from itself:

- The fetch always goes to the loopback address `127.0.0.1` on the connector's own local port
  (`request.getLocalPort()`), first over `http` and then over `https`. It is never sent to the host
  or port taken from the request's `Host` header. The original host is only passed on as the `Host`
  header so the same profile or tenant is resolved, together with the viewer's `JSESSIONID`.
- Only a `src` that is a clean path inside the webapp context is fetched (no `..`, `//`, `;`,
  backslashes, schemes or encoded dots, slashes, backslashes, semicolons or percent signs).
- Redirects are not followed.
- Only an HTTP `200` response with an `image/*` content type of at most 5 MB is inlined. Any other
  response leaves the image as a URL.

If the request's local port is not a plain HTTP or HTTPS connector that the server can reach on
loopback (for example an AJP connector behind Apache httpd, or a connector bound only to a
non-loopback address), set the JVM system property `wflow.img2base64.localUrl` to the base URL the
server should use to reach itself, for example:

```
-Dwflow.img2base64.localUrl=http://10.0.0.5:8080
```

The value must be `http` or `https` with a host. When a valid value is set, only that URL is tried;
an invalid value is logged and ignored, and the loopback default above is used instead. An `https`
value is verified normally, so a self-signed certificate on that URL makes the fetch fail.

The image also stays as a URL, instead of being inlined, when there is no working local URL, when
the request has no usable `Host` header, or when the `src` contains a control character.


## Contributing

Joget is an open source project and if you would like to contribute, please refer to [How to Contribute](https://kb.joget.org/jw/web/userview/jdocs/docs/DX9/how-to-contribute).
