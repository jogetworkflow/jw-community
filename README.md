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


### Datalist row action rules: `REGEX` / `NOT REGEX` (wflow-commons `TimeLimitedRegex`)

A row action's visibility rule with the `REGEX` or `NOT REGEX` operator runs the designer's regular expression on the
request thread, once per row. Java's regex engine has no timeout, so `DataListDecorator` (and the enterprise Information
Tile component, which has the same rules) runs it through `TimeLimitedRegex.Budget`:

- All regex rules of one list render share a 2 s budget. When it runs out, the rule is treated as not met (the action is
  hidden) for that row and every later row, and one WARN line is logged.
- Some patterns are refused before they run, and only that rule is not met. These are patterns longer than 1,000
  characters, patterns whose required counts multiply past 10,000, such as `((a{100}){100}){100}` (a single count
  above 10,000, such as `.{10001,}`, counts too), and patterns that turn on comments mode `(?x)`. Quoting `\Q..\E` and
  control escapes `\cX` are read the way Java reads them, so they cannot hide a count. Optional counts such as `.{0,20000}` are fine.
- Ordinary patterns match exactly as `String.matches` did. An invalid pattern still fails as before.

- Patterns with more than 256 ways to match nothing are refused before they run. Each group that can match nothing in
  two ways doubles the count, for example 9 or more copies of `(?:a?)?` or `(?:)?` in a row, or `(?:a?|b?)` written out
  many times. The engine tries all those ways without reading the row's value, so the time limit would never be checked.
  A count with nothing before it (`{3}`) and a quantifier stacked on another are refused too. Common validators are
  unaffected.

Limit: this stops the common runaway patterns, such as `(.*?){14}Z`, but it is not a guarantee. A linear-time engine
would close the rest; it is tracked as a follow-up.

### `#exp.…#` hash variable (`ExpressionHashVariable`)

`#exp` runs a Spring expression (SpEL) with a fixed allowlist: plain values (strings, numbers, booleans, dates and
`java.util` collections) and a short list of their methods. Types, beans, constructors, assignment and static access are
refused, and one expression is capped in time and size. Two details:

- The `matches` operator (`'a' matches 'b'`) is refused: it runs Spring's own regex with no time limit. Use
  `'a'.matches('b')`, which runs through `TimeLimitedRegex`.
- `repeat` checks its count the way Spring reads it, so a quoted count (`'x'.repeat('900000000')`) is size-checked too.

A refused expression returns no value and is logged.

### App log viewer access (`LogViewerEndpoint`)

The app log socket (`/web/applog/{appId}`) is open by URL to every designer role, so the endpoint checks the user's
directory roles when the socket opens. It allows administrators, the app's delegated designers, and a user with App
Creator who created the latest or the published version. The system log (`CONSOLE_LOG`) is for administrators only, and
a Cloud tenant reads only its own logs. Any other user's socket is closed before a line is sent.

### Admin roles in the directory (`UserDaoImpl.adminRoleFilter`)

Every save of a directory user (Setup Users, and forms using the Directory User Form Binder) checks the admin roles
it carries: ROLE_ADMIN, ROLE_SYSADMIN and ROLE_SYSTEM_MANAGER, in any letter case or with spaces.

- An administrator (a stored ROLE_ADMIN or ROLE_SYSADMIN, not an app designer's per-app elevation) and the system
  may assign any of them.
- A System Manager keeps ROLE_SYSTEM_MANAGER, and keeps ROLE_ADMIN and ROLE_SYSADMIN only on a user who already
  holds them as stored. Saving an administrator (say, a name change) keeps them an administrator, but a System
  Manager cannot grant either role, to anyone or to themselves.
- Anyone else has these roles removed silently; a user left with no role gets ROLE_USER.

An administrator account (a stored ROLE_ADMIN or ROLE_SYSADMIN) can be changed only by a system administrator: an
administrator or a System Manager. In Setup Users any other user, such as one with only the directory permission,
cannot open or submit its edit form (password, email, name, roles, status), toggle its status, delete it, or change
its groups or report-to; the edit submit shows "Only an administrator can change an administrator account."

The same rule applies to the Directory User Form Binder (a form that saves or deletes a directory user) and to the
group page: only a system administrator can change an administrator account or assign an administrator role through
a form, and only a system administrator can add an administrator to a group or remove one from it on the group page.
Deleting a whole group still removes its members, administrators included. A System Manager still cannot grant
ROLE_ADMIN or ROLE_SYSADMIN to anyone (see the list above).

A System Manager remains administrator-equivalent through the settings they can reach
(plugin upload, master login, directory manager, identity providers, MFA administration), so the role should be given
only to people trusted as administrators.

## Contributing

Joget is an open source project and if you would like to contribute, please refer to [How to Contribute](https://kb.joget.org/jw/web/userview/jdocs/docs/DX9/how-to-contribute).
