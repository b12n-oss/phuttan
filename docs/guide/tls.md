# TLS

`:ssl-verify` picks how much of the server's certificate phuttan checks. It takes `:full`, `:ca-only` or `:none`, and in a URI the strings `full`, `ca-only` and `none`. `:ssl-ca` is the path of a CA bundle.

| Mode | Chain and validity | Hostname | Needs `:ssl-ca` |
|---|---|---|---|
| `:full` (default) | checked | checked | no |
| `:ca-only` | checked | skipped | yes |
| `:none` | skipped | skipped | no |

## :full

This is the default. For a remote host, libmariadb checks the certificate chain and the hostname. For `127.0.0.1` it skips the hostname check, and it skips the chain check as well unless you gave `:ssl-ca`. That keeps a local development server with a self-signed certificate usable, and as soon as you supply a CA the chain is verified against it.

phuttan turns on libmariadb's TLS requirement and certificate check itself instead of relying on the library's defaults, because a build can ship with both off. Ubuntu 26.04's `libmariadb3` does, and without these settings it would connect in plain text. A server that doesn't offer TLS is refused.

```clojure
{:dbtype "mysql" :host "db.example.com" :dbname "app"
 :user "app" :password "secret"
 :ssl-ca "/path/to/ca.pem"}
```

## :ca-only

`:ca-only` needs `:ssl-ca`, and without it the connection spec is refused with "ssl-verify ca-only needs ssl-ca". It checks the chain and the validity period and skips only the hostname match. Use it when a server's certificate is signed by a CA you trust but doesn't carry the name you connect by.

Under the hood phuttan installs a verification callback that calls libmariadb's own check with the hostname bit cleared, so nothing about the chain is weakened. A CA that didn't sign the server's certificate still fails, with an error like `TLS/SSL error: self-signed certificate in certificate chain`.

The callback needs libmariadb to export `ma_pvio_tls_verify_server_cert`. Homebrew's build does, but Ubuntu 26.04's doesn't, and there phuttan refuses `:ca-only` before connecting with "ssl-verify ca-only isn't available with this libmariadb build". Use `:full` with `:ssl-ca` instead when the certificate carries the name you connect by.

## :none

`:none` turns verification off, and it does so even when `:ssl-ca` is set. The connection is still encrypted when the server offers TLS, but anyone in the middle can impersonate the server. With no CA at all it drops TLS and connects in the clear. Use it for a throwaway local server and nowhere else.

## Aurora with the RDS bundle

Open Aurora MySQL like this, with the cluster endpoint, database, user and password filled in:

```clojure
(def aurora {:dbtype "mysql"
             :host "<cluster-endpoint>" :dbname "<database>"
             :user "<user>" :password "<password>"
             :read-only true
             :ssl-ca "/path/to/global-bundle.pem"
             :ssl-verify :ca-only})
```

Download the RDS global certificate bundle from AWS yourself and point `:ssl-ca` at it. phuttan doesn't ship it. `:ca-only` keeps the chain check, so the connection is encrypted and the server still has to be one the bundle vouches for. The hostname check is the part skipped.

On a libmariadb that refuses `:ca-only`, such as Ubuntu 26.04's, connect by the cluster endpoint name AWS gives you, which the RDS certificate covers, and leave `:ssl-verify` at `:full`. `:ca-only` is only needed when you connect through a name of your own, such as a DNS alias that points at the endpoint.

The same map as a URI, with the CA path percent-encoded where needed:

```
mysql://<user>:<password>@<cluster-endpoint>:3306/<database>?read-only=true&ssl-ca=/path/to/global-bundle.pem&ssl-verify=ca-only
```

Keep `:read-only true` on, as described under [Read-only mode](read-only.md).
