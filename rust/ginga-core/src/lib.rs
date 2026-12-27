//! Nucleo Rust do Navegador do Ginga.
//!
//! Modo 1 (extracao sem navegador): busca HTTP/HTTPS direta e parser
//! HTML, devolvendo texto e links filtrados com teto de tamanho — o
//! caminho mais parecido com o `obscura fetch`, sem WebView, sem
//! pintura e com memoria minima. O filtro aqui e o que economiza
//! tokens: so o trecho relevante volta para o agente.

use scraper::{Html, Selector};
use serde_json::{json, Value};
use std::collections::HashSet;
use std::time::Duration;

/// Teto padrao de caracteres de texto devolvidos numa extracao.
pub const MAX_TEXT_PADRAO: usize = 6_000;
/// Teto de links devolvidos numa extracao.
pub const MAX_LINKS: usize = 60;
/// Teto de bytes baixados no modo 1 (protege memoria e dados moveis).
pub const MAX_BYTES: usize = 2_000_000;

/// A faixa 100.64.0.0/10 e a faixa CGNAT que o Tailscale usa para os
/// enderecos da tailnet. So conexoes dessa faixa podem comandar o app.
pub fn ip_na_faixa_tailscale(ip: &str) -> bool {
    // IPv4 mapeado em IPv6 (::ffff:100.64.0.1) conta como o IPv4.
    let limpo = ip.trim().to_ascii_lowercase();
    let limpo = limpo.strip_prefix("::ffff:").unwrap_or(&limpo);
    let partes: Vec<&str> = limpo.split('.').collect();
    if partes.len() != 4 {
        return false;
    }
    let mut octetos = [0u16; 4];
    for (i, p) in partes.iter().enumerate() {
        match p.parse::<u16>() {
            Ok(v) if v <= 255 => octetos[i] = v,
            _ => return false,
        }
    }
    octetos[0] == 100 && (64..=127).contains(&octetos[1])
}

/// Colapsa espacos/quebras repetidas e corta no teto, marcando o corte.
pub fn filtrar_texto(bruto: &str, max_chars: usize) -> String {
    let mut saida = String::with_capacity(bruto.len().min(max_chars + 16));
    let mut ultimo_espaco = true; // evita espaco inicial
    let mut cortou = false;
    let mut contagem = 0usize;
    let mut caracteres = bruto.chars().peekable();
    while let Some(ch) = caracteres.next() {
        if ch.is_whitespace() {
            if !ultimo_espaco {
                saida.push(' ');
                contagem += 1;
                ultimo_espaco = true;
            }
        } else {
            saida.push(ch);
            contagem += 1;
            ultimo_espaco = false;
        }
        if contagem >= max_chars {
            // So marca corte se ainda resta conteudo de verdade.
            cortou = caracteres.any(|c| !c.is_whitespace());
            break;
        }
    }
    let mut texto = saida.trim_end().to_string();
    if cortou {
        texto.push_str(" [...]");
    }
    texto
}

/// Resolve um href contra a URL base de forma simples (absoluto,
/// relativo a raiz, relativo ao diretorio). Devolve None para
/// esquemas que nao interessam (javascript:, mailto:, #ancora...).
pub fn resolver_url(base: &str, href: &str) -> Option<String> {
    let href = href.trim();
    if href.is_empty() || href.starts_with('#') {
        return None;
    }
    let minusculo = href.to_ascii_lowercase();
    for esquema in ["javascript:", "mailto:", "tel:", "data:", "blob:"] {
        if minusculo.starts_with(esquema) {
            return None;
        }
    }
    if minusculo.starts_with("http://") || minusculo.starts_with("https://") {
        return Some(href.to_string());
    }
    // Origem da base: esquema://host[:porta]
    let fim_esquema = base.find("://")? + 3;
    let resto = &base[fim_esquema..];
    let fim_host = resto.find('/').unwrap_or(resto.len());
    let origem = &base[..fim_esquema + fim_host];
    if let Some(sem_barras) = href.strip_prefix("//") {
        let esquema = &base[..base.find(':')?];
        return Some(format!("{esquema}://{sem_barras}"));
    }
    if href.starts_with('/') {
        return Some(format!("{origem}{href}"));
    }
    // Relativo ao diretorio da pagina atual.
    let caminho = &resto[fim_host..];
    let diretorio = match caminho.rfind('/') {
        Some(i) => &caminho[..=i],
        None => "/",
    };
    Some(format!("{origem}{diretorio}{href}"))
}

/// Extrai titulo, texto visivel e links de um HTML ja baixado.
/// Devolve JSON compacto: {ok, modo, titulo, texto, links:[{t,u}]}.
pub fn extrair_html(html: &str, url_base: &str, max_chars: usize) -> Value {
    let documento = Html::parse_document(html);

    let titulo = Selector::parse("title")
        .ok()
        .and_then(|sel| documento.select(&sel).next())
        .map(|el| filtrar_texto(&el.text().collect::<String>(), 200))
        .unwrap_or_default();

    // Texto: prefere <main>/<article>; senao o body inteiro. Scripts,
    // estilos e navegacao repetida ficam fora pelo seletor de blocos.
    let mut texto_bruto = String::new();
    let seletor_blocos =
        Selector::parse("main p, main li, main h1, main h2, main h3, article p, article li, article h1, article h2, article h3")
            .expect("seletor fixo valido");
    for el in documento.select(&seletor_blocos) {
        if texto_bruto.len() > max_chars * 4 + 4_000 {
            break;
        }
        let trecho = el.text().collect::<String>();
        if trecho.trim().len() > 1 {
            texto_bruto.push_str(trecho.trim());
            texto_bruto.push('\n');
        }
    }
    if texto_bruto.trim().len() < 200 {
        texto_bruto.clear();
        let seletor_tudo = Selector::parse("body p, body li, body h1, body h2, body h3, body td")
            .expect("seletor fixo valido");
        for el in documento.select(&seletor_tudo) {
            let trecho = el.text().collect::<String>();
            if trecho.trim().len() > 1 {
                texto_bruto.push_str(trecho.trim());
                texto_bruto.push('\n');
            }
        }
    }
    let texto = filtrar_texto(&texto_bruto, max_chars);

    // Links com texto, sem duplicar URL, com teto.
    let mut links: Vec<Value> = Vec::new();
    let mut vistos: HashSet<String> = HashSet::new();
    if let Ok(sel) = Selector::parse("a[href]") {
        for el in documento.select(&sel) {
            if links.len() >= MAX_LINKS {
                break;
            }
            let href = match el.value().attr("href") {
                Some(h) => h,
                None => continue,
            };
            let url = match resolver_url(url_base, href) {
                Some(u) => u,
                None => continue,
            };
            if !vistos.insert(url.clone()) {
                continue;
            }
            let rotulo = filtrar_texto(&el.text().collect::<String>(), 80);
            if rotulo.is_empty() {
                continue;
            }
            links.push(json!({"t": rotulo, "u": url}));
        }
    }

    json!({
        "ok": true,
        "modo": 1,
        "url": url_base,
        "titulo": titulo,
        "texto": texto,
        "links": links,
    })
}

/// IP privado/local/reservado nao pode ser alvo do modo 1: o celular
/// nao vira ponte para roteador, localhost ou outros aparelhos da
/// tailnet (SSRF). Vale para o host literal e para o que o DNS
/// resolver; redirects sao revalidados a cada salto.
pub fn ip_privado_ou_local(ip: &std::net::IpAddr) -> bool {
    match ip {
        std::net::IpAddr::V4(v4) => {
            let o = v4.octets();
            v4.is_private()
                || v4.is_loopback()
                || v4.is_link_local()
                || v4.is_multicast()
                || v4.is_broadcast()
                || v4.is_unspecified()
                || v4.is_documentation()
                || (o[0] == 100 && (64..=127).contains(&o[1]))
                || (o[0] == 198 && (18..=19).contains(&o[1]))
                || o[0] >= 240
        }
        std::net::IpAddr::V6(v6) => {
            if let Some(v4) = v6.to_ipv4_mapped() {
                return ip_privado_ou_local(&std::net::IpAddr::V4(v4));
            }
            let seg = v6.segments();
            v6.is_loopback()
                || v6.is_unspecified()
                || v6.is_multicast()
                || (seg[0] & 0xfe00) == 0xfc00
                || (seg[0] & 0xffc0) == 0xfe80
                || (seg[0] == 0xfd7a && seg[1] == 0x115c) // faixa IPv6 do Tailscale
        }
    }
}

/// Valida esquema/host da URL e resolve o DNS barrando IP privado.
/// Resta um TOCTOU classico (DNS mudar entre a checagem e a conexao);
/// a barreira principal e nao aceitar alvo interno conhecido.
pub fn url_publica_permitida(url: &str) -> Result<(), String> {
    let parsed = reqwest::Url::parse(url).map_err(|_| "URL invalida".to_string())?;
    if parsed.scheme() != "http" && parsed.scheme() != "https" {
        return Err("esquema nao permitido".into());
    }
    let host = parsed.host_str().ok_or("URL sem host")?.to_ascii_lowercase();
    if host == "localhost"
        || host.ends_with(".localhost")
        || host.ends_with(".local")
        || host.ends_with(".internal")
        || host.ends_with(".home.arpa")
    {
        return Err("host local nao permitido".into());
    }
    if let Ok(ip) = host.trim_matches(|c| c == '[' || c == ']').parse::<std::net::IpAddr>() {
        if ip_privado_ou_local(&ip) {
            return Err("IP privado/local nao permitido".into());
        }
        return Ok(());
    }
    let porta = parsed.port_or_known_default().unwrap_or(443);
    match std::net::ToSocketAddrs::to_socket_addrs(&(host.as_str(), porta)) {
        Ok(enderecos) => {
            let mut algum = false;
            for endereco in enderecos {
                algum = true;
                if ip_privado_ou_local(&endereco.ip()) {
                    return Err("host resolve para IP privado/local".into());
                }
            }
            if algum {
                Ok(())
            } else {
                Err("host nao resolveu".into())
            }
        }
        Err(_) => Err("host nao resolveu".into()),
    }
}

/// Modo 1 completo: baixa a URL (HTTPS com rustls, sem cookies — o
/// perfil com login vive no WebView, modos 2/3) e extrai.
pub fn buscar_e_extrair(url: &str, max_chars: usize) -> Value {
    if let Err(motivo) = url_publica_permitida(url) {
        return json!({"ok": false, "modo": 1, "erro_tipo": "bloqueio",
                      "erro": format!("bloqueado: {motivo}")});
    }
    let cliente = match reqwest::blocking::Client::builder()
        .timeout(Duration::from_secs(20))
        .redirect(reqwest::redirect::Policy::custom(|tentativa| {
            if tentativa.previous().len() >= 5 {
                tentativa.error("redirects demais")
            } else if url_publica_permitida(tentativa.url().as_str()).is_err() {
                tentativa.error("redirect para alvo nao permitido")
            } else {
                tentativa.follow()
            }
        }))
        .user_agent("Mozilla/5.0 (Linux; Android 14; SM-S908E) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36 NavegadorGinga/0.1")
        .build()
    {
        Ok(c) => c,
        Err(e) => return json!({"ok": false, "modo": 1, "erro": format!("cliente: {e}")}),
    };
    let resposta = match cliente.get(url).send() {
        Ok(r) => r,
        Err(e) => return json!({"ok": false, "modo": 1, "erro": format!("rede: {e}")}),
    };
    let status = resposta.status().as_u16();
    let url_final = resposta.url().to_string();
    let tipo = resposta
        .headers()
        .get(reqwest::header::CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .unwrap_or("")
        .to_ascii_lowercase();
    if !tipo.contains("html") && !tipo.contains("text") && !tipo.is_empty() {
        return json!({"ok": false, "modo": 1, "status": status,
                      "erro": format!("conteudo nao e HTML ({tipo}); subir para o modo 2")});
    }
    use std::io::Read;
    let mut bytes: Vec<u8> = Vec::new();
    let mut leitor = resposta.take((MAX_BYTES + 1) as u64);
    if let Err(e) = leitor.read_to_end(&mut bytes) {
        return json!({"ok": false, "modo": 1, "erro": format!("leitura: {e}")});
    }
    if bytes.len() > MAX_BYTES {
        return json!({"ok": false, "modo": 1, "status": status,
                      "erro": "pagina grande demais para o modo 1; subir para o modo 2"});
    }
    let html = String::from_utf8_lossy(&bytes);
    let mut resultado = extrair_html(&html, &url_final, max_chars);
    resultado["status"] = json!(status);
    // Texto vazio ou quase: provavelmente nasce via JavaScript.
    let texto_len = resultado["texto"].as_str().map(|t| t.len()).unwrap_or(0);
    if texto_len < 120 {
        resultado["ok"] = json!(false);
        resultado["erro"] = json!("pouco texto sem JavaScript; subir para o modo 2");
    }
    resultado
}

/// Ponto de entrada simples para o JNI e para testes: JSON em, JSON fora.
/// Entrada: {"url": "...", "max": 6000}
pub fn extrair_json(entrada: &str) -> String {
    let pedido: Value = serde_json::from_str(entrada).unwrap_or_else(|_| json!({}));
    let url = pedido["url"].as_str().unwrap_or("");
    let max = pedido["max"]
        .as_u64()
        .map(|v| v as usize)
        .unwrap_or(MAX_TEXT_PADRAO)
        .clamp(200, 30_000);
    if !(url.starts_with("http://") || url.starts_with("https://")) {
        return json!({"ok": false, "modo": 1, "erro": "URL invalida"}).to_string();
    }
    buscar_e_extrair(url, max).to_string()
}

#[cfg(feature = "android")]
mod jni_bridge {
    use jni::objects::{JClass, JString};
    use jni::sys::jstring;
    use jni::JNIEnv;

    /// Java_br_dev_navegadorginga_Core_nativeExtrair
    #[no_mangle]
    pub extern "system" fn Java_br_dev_navegadorginga_Core_nativeExtrair(
        mut env: JNIEnv,
        _classe: JClass,
        entrada: JString,
    ) -> jstring {
        let pedido: String = env
            .get_string(&entrada)
            .map(|s| s.into())
            .unwrap_or_default();
        let resposta = std::panic::catch_unwind(|| super::extrair_json(&pedido))
            .unwrap_or_else(|_| {
                "{\"ok\":false,\"modo\":1,\"erro\":\"falha interna do nucleo\"}".to_string()
            });
        match env.new_string(resposta) {
            Ok(s) => s.into_raw(),
            Err(_) => std::ptr::null_mut(),
        }
    }

    /// Java_br_dev_navegadorginga_Core_nativeIpTailscale
    #[no_mangle]
    pub extern "system" fn Java_br_dev_navegadorginga_Core_nativeIpTailscale(
        mut env: JNIEnv,
        _classe: JClass,
        ip: JString,
    ) -> bool {
        let ip: String = env.get_string(&ip).map(|s| s.into()).unwrap_or_default();
        super::ip_na_faixa_tailscale(&ip)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn faixa_tailscale_aceita_100_64_a_100_127() {
        assert!(ip_na_faixa_tailscale("100.64.0.1"));
        assert!(ip_na_faixa_tailscale("100.100.5.9"));
        assert!(ip_na_faixa_tailscale("100.127.255.254"));
    }

    #[test]
    fn faixa_tailscale_recusa_fora_e_invalido() {
        assert!(!ip_na_faixa_tailscale("100.63.0.1"));
        assert!(!ip_na_faixa_tailscale("100.128.0.1"));
        assert!(!ip_na_faixa_tailscale("192.168.0.10"));
        assert!(!ip_na_faixa_tailscale("10.0.0.5"));
        assert!(!ip_na_faixa_tailscale("8.8.8.8"));
        assert!(!ip_na_faixa_tailscale("100.100.1"));
        assert!(!ip_na_faixa_tailscale("100.100.1.999"));
        assert!(!ip_na_faixa_tailscale("abc"));
        assert!(!ip_na_faixa_tailscale(""));
    }

    #[test]
    fn filtro_colapsa_espacos_e_corta() {
        assert_eq!(filtrar_texto("  a \n\n  b\t c ", 100), "a b c");
        let longo = "x ".repeat(500);
        let cortado = filtrar_texto(&longo, 50);
        assert!(cortado.ends_with("[...]"));
        assert!(cortado.chars().count() <= 56);
    }

    #[test]
    fn resolver_url_cobre_relativos_e_recusa_esquemas() {
        let base = "https://exemplo.com/blog/post.html";
        assert_eq!(
            resolver_url(base, "/sobre").as_deref(),
            Some("https://exemplo.com/sobre")
        );
        assert_eq!(
            resolver_url(base, "outro.html").as_deref(),
            Some("https://exemplo.com/blog/outro.html")
        );
        assert_eq!(
            resolver_url(base, "//cdn.exemplo.com/a.js").as_deref(),
            Some("https://cdn.exemplo.com/a.js")
        );
        assert_eq!(
            resolver_url(base, "https://outro.com/x").as_deref(),
            Some("https://outro.com/x")
        );
        assert_eq!(resolver_url(base, "javascript:void(0)"), None);
        assert_eq!(resolver_url(base, "mailto:a@b.com"), None);
        assert_eq!(resolver_url(base, "#topo"), None);
    }

    #[test]
    fn extrair_html_titulo_texto_e_links_sem_duplicar() {
        let html = r#"<html><head><title>Pagina Teste</title>
            <script>var segredo = 1;</script></head>
            <body><nav><a href="/menu">Menu</a></nav>
            <main><h1>Manchete</h1>
            <p>Primeiro paragrafo com conteudo de verdade para ler.</p>
            <p>Segundo paragrafo tambem com conteudo suficiente aqui.</p>
            <p>Terceiro paragrafo para passar do minimo de texto util.</p>
            <a href="/alvo">Abrir alvo</a>
            <a href="/alvo">Abrir alvo de novo</a>
            <a href="javascript:void(0)">Nao entra</a>
            </main></body></html>"#;
        let r = extrair_html(html, "https://exemplo.com/pagina", 6_000);
        assert_eq!(r["ok"], true);
        assert_eq!(r["titulo"], "Pagina Teste");
        let texto = r["texto"].as_str().unwrap();
        assert!(texto.contains("Manchete"));
        assert!(texto.contains("Primeiro paragrafo"));
        assert!(!texto.contains("segredo"));
        let links = r["links"].as_array().unwrap();
        let urls: Vec<&str> = links.iter().filter_map(|l| l["u"].as_str()).collect();
        assert!(urls.contains(&"https://exemplo.com/alvo"));
        assert_eq!(urls.iter().filter(|u| **u == "https://exemplo.com/alvo").count(), 1);
    }

    #[test]
    fn ssrf_bloqueia_privado_local_e_tailnet() {
        for url in [
            "http://127.0.0.1/admin",
            "http://192.168.0.1/",
            "http://10.0.0.5/",
            "http://100.100.1.2:8770/cmd",
            "http://[::1]/",
            "http://[fd7a:115c:a1e0::1]/",
            "https://localhost/x",
            "https://roteador.local/",
            "file:///etc/passwd",
        ] {
            assert!(url_publica_permitida(url).is_err(), "{url}");
        }
        assert!(url_publica_permitida("https://8.8.8.8/").is_ok());
        assert!(ip_na_faixa_tailscale("::ffff:100.100.1.2"));
    }

    #[test]
    fn extrair_json_recusa_url_invalida_sem_rede() {
        let r: Value = serde_json::from_str(&extrair_json(r#"{"url":"ftp://x"}"#)).unwrap();
        assert_eq!(r["ok"], false);
    }
}
