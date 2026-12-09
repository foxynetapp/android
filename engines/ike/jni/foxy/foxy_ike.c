/*
 * Foxy's IKEv2 runner on Android: charon + libipsec (userspace ESP in UDP) inside Foxy's VpnService.
 * It plays the part of strongSwan's Android app bridge (libandroidbridge), without JNI: Kotlin calls these
 * functions through JNA and gets three callbacks (protect a socket, build the VPN interface, report status).
 *
 * Copyright (C) FoxyNet contributors. GPLv3 (strongSwan is GPLv2 or later).
 */

#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <pthread.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <sys/socket.h>
#include <android/log.h>

#include <library.h>
#include <daemon.h>
#include <ipsec.h>
#include <credentials/sets/mem_cred.h>
#include <attributes/attribute_handler.h>
#include <threading/mutex.h>
#include <collections/linked_list.h>

#include "foxy_ike.h"

/* the charon plugins (all built into the libraries) */
#define PLUGINS "openssl fips-prf random nonce pubkey curve25519 chapoly pkcs1 pkcs8 pem xcbc hmac kdf x509 " \
	"socket-default eap-identity eap-mschapv2 eap-md5 eap-gtc android-log"

static foxy_ike_callbacks_t cb;
static mem_cred_t *creds;
static mutex_t *lock;
static int tun_fd = -1;
static int wake[2] = {-1, -1};
static pthread_t tun_thread;
static bool tun_running, reported_up, stopping;
static linked_list_t *dns; /* host_t */
static int mtu = 1400;

/* L2TP/IPsec (transport mode): L2TP datagrams go between Go (l2tp_go) and ESP here through a socketpair */
static bool transport;
static uint32_t l2tp_reqid;
static int l2tp_c = -1, l2tp_go = -1;
static pthread_t l2tp_thread;
static bool l2tp_running;

extern esp_packet_t *foxy_esp_create_from_packet(packet_t *packet);
extern esp_packet_t *foxy_esp_create_transport(host_t *src, host_t *dst, chunk_t udp);

int foxy_protect(int fd)
{
	return cb.protect ? cb.protect(fd) : 1;
}

static void status(int code, const char *text)
{
	if (cb.status)
	{
		cb.status(code, text ? text : "");
	}
}

/* ---------- DNS servers the gateway assigns (attribute handler) ---------- */

static bool attr_handle(attribute_handler_t *this, ike_sa_t *ike_sa, configuration_attribute_type_t type, chunk_t data)
{
	host_t *h = NULL;
	if (type == INTERNAL_IP4_DNS && data.len == 4)
	{
		h = host_create_from_chunk(AF_INET, data, 0);
	}
	else if (type == INTERNAL_IP6_DNS && data.len == 16)
	{
		h = host_create_from_chunk(AF_INET6, data, 0);
	}
	if (!h)
	{
		return FALSE;
	}
	lock->lock(lock);
	dns->insert_last(dns, h);
	lock->unlock(lock);
	return TRUE;
}

static void attr_release(attribute_handler_t *this, ike_sa_t *ike_sa, configuration_attribute_type_t type, chunk_t data)
{
}

typedef struct {
	enumerator_t public;
	int i;
} dns_req_enum_t;

static bool dns_req_enumerate(enumerator_t *e, va_list args)
{
	dns_req_enum_t *this = (dns_req_enum_t*)e;
	configuration_attribute_type_t *type;
	chunk_t *data;
	VA_ARGS_VGET(args, type, data);
	if (this->i >= 2)
	{
		return FALSE;
	}
	*type = this->i++ == 0 ? INTERNAL_IP4_DNS : INTERNAL_IP6_DNS;
	*data = chunk_empty;
	return TRUE;
}

static enumerator_t *attr_enumerate(attribute_handler_t *this, ike_sa_t *ike_sa, linked_list_t *vips)
{
	dns_req_enum_t *e;
	INIT(e, .public = { .enumerate = enumerator_enumerate_default, .venumerate = dns_req_enumerate,
						.destroy = (void*)free });
	return &e->public;
}

static attribute_handler_t attr_handler = {
	.handle = attr_handle,
	.release = attr_release,
	.create_attribute_enumerator = attr_enumerate,
};

/* ---------- packets between the VPN interface and libipsec ---------- */

CALLBACK(send_esp, void, void *data, esp_packet_t *packet, bool encap)
{
	/* always UDP-encapsulated: apps can't send raw ESP */
	charon->sender->send_no_marker(charon->sender, (packet_t*)packet);
}

/* inbound transport-mode ESP: decrypt with the SA and hand the L2TP payload (after the UDP header) to Go */
static void l2tp_inbound(packet_t *packet)
{
	esp_packet_t *esp = foxy_esp_create_from_packet(packet);
	uint32_t spi;
	ipsec_sa_t *sa;

	if (!esp->parse_header(esp, &spi))
	{
		esp->destroy(esp);
		return;
	}
	sa = ipsec->sas->checkout_by_spi(ipsec->sas, spi, esp->get_destination(esp));
	if (!sa)
	{
		esp->destroy(esp);
		return;
	}
	if (!sa->is_inbound(sa) || esp->decrypt(esp, sa->get_esp_context(sa)) != SUCCESS)
	{
		ipsec->sas->checkin(ipsec->sas, sa);
		esp->destroy(esp);
		return;
	}
	ip_packet_t *payload = esp->get_payload(esp);
	chunk_t udp = payload ? payload->get_encoding(payload) : chunk_empty;
	sa->update_usestats(sa, udp.len);
	ipsec->sas->checkin(ipsec->sas, sa);
	if (esp->get_next_header(esp) == IPPROTO_UDP && udp.len > 8 && l2tp_c >= 0)
	{
		send(l2tp_c, udp.ptr + 8, udp.len - 8, MSG_DONTWAIT);
	}
	esp->destroy(esp);
}

CALLBACK(receiver_esp_cb, void, void *data, packet_t *packet)
{
	if (transport)
	{
		l2tp_inbound(packet);
		return;
	}
	ipsec->processor->queue_inbound(ipsec->processor, esp_packet_create_from_packet(packet));
}

/* outbound: each datagram from Go becomes UDP 1701 -> 1701 (checksum 0, RFC 3948) in transport-mode ESP */
static void *l2tp_loop(void *arg)
{
	uint8_t buf[65536];
	while (TRUE)
	{
		ssize_t n = recv(l2tp_c, buf + 8, sizeof(buf) - 8, 0);
		if (n <= 0)
		{
			if (n < 0 && errno == EINTR)
			{
				continue;
			}
			break;
		}
		buf[0] = 1701 >> 8; buf[1] = 1701 & 0xff;
		buf[2] = 1701 >> 8; buf[3] = 1701 & 0xff;
		buf[4] = (n + 8) >> 8; buf[5] = (n + 8) & 0xff;
		buf[6] = buf[7] = 0;
		bool acquire = FALSE;
		ipsec_sa_t *sa = ipsec->sas->checkout_by_reqid(ipsec->sas, l2tp_reqid, FALSE, &acquire);
		if (!sa)
		{
			continue;
		}
		host_t *src = sa->get_source(sa), *dst = sa->get_destination(sa);
		esp_packet_t *esp = foxy_esp_create_transport(src->clone(src), dst->clone(dst), chunk_create(buf, n + 8));
		if (esp->encrypt(esp, sa->get_esp_context(sa), sa->get_spi(sa)) != SUCCESS)
		{
			ipsec->sas->checkin(ipsec->sas, sa);
			esp->destroy(esp);
			continue;
		}
		sa->update_usestats(sa, n + 8);
		ipsec->sas->checkin(ipsec->sas, sa);
		charon->sender->send_no_marker(charon->sender, (packet_t*)esp);
	}
	return NULL;
}

/* the Go end of the L2TP socketpair, once the transport-mode SA is up (ownership passes); -1 otherwise */
int foxy_ike_l2tp_fd(void)
{
	int fd = l2tp_go;
	l2tp_go = -1;
	return fd;
}

CALLBACK(deliver_plain, void, void *data, ip_packet_t *packet)
{
	chunk_t c = packet->get_encoding(packet);
	if (tun_fd >= 0 && write(tun_fd, c.ptr, c.len) < 0)
	{
		DBG2(DBG_KNL, "writing to the VPN interface failed: %s", strerror(errno));
	}
	packet->destroy(packet);
}

static void *tun_loop(void *arg)
{
	uint8_t buf[65536];
	struct pollfd p[2] = { { .fd = tun_fd, .events = POLLIN }, { .fd = wake[0], .events = POLLIN } };
	while (TRUE)
	{
		if (poll(p, 2, -1) < 0)
		{
			if (errno == EINTR)
			{
				continue;
			}
			break;
		}
		if (p[1].revents)
		{
			break;
		}
		if (p[0].revents & (POLLERR | POLLHUP | POLLNVAL))
		{
			break;
		}
		ssize_t n = read(tun_fd, buf, sizeof(buf));
		if (n <= 0)
		{
			if (n < 0 && errno == EINTR)
			{
				continue;
			}
			break;
		}
		ip_packet_t *ip = ip_packet_create(chunk_clone(chunk_create(buf, n)));
		if (ip)
		{
			ipsec->processor->queue_outbound(ipsec->processor, ip);
		}
	}
	return NULL;
}

/* Builds the VPN interface once the CHILD_SA is up: the virtual IPs, all routes, the gateway's DNS. */
static bool open_tun(ike_sa_t *ike_sa)
{
	char spec[2048] = "";
	size_t off = 0;
	enumerator_t *e;
	host_t *vip;
	bool v4 = FALSE, v6 = FALSE;

	e = ike_sa->create_virtual_ip_enumerator(ike_sa, TRUE);
	while (e->enumerate(e, &vip))
	{
		bool is4 = vip->get_family(vip) == AF_INET;
		off += snprintf(spec + off, sizeof(spec) - off, "addr %H/%d\n", vip, is4 ? 32 : 128);
		v4 |= is4;
		v6 |= !is4;
	}
	e->destroy(e);
	if (!v4 && !v6)
	{
		status(FOXY_IKE_FAILED, "the server assigned no virtual IP");
		return FALSE;
	}
	/* IPv6 is routed into the tunnel even without an address: it is dropped there rather than leaking */
	off += snprintf(spec + off, sizeof(spec) - off, "route 0.0.0.0/0\nroute ::/0\n");
	lock->lock(lock);
	e = dns->create_enumerator(dns);
	while (e->enumerate(e, &vip))
	{
		off += snprintf(spec + off, sizeof(spec) - off, "dns %H\n", vip);
	}
	e->destroy(e);
	lock->unlock(lock);
	snprintf(spec + off, sizeof(spec) - off, "mtu %d\n", mtu);

	int fd = cb.open_tun ? cb.open_tun(spec) : -1;
	if (fd < 0)
	{
		status(FOXY_IKE_FAILED, "the VPN interface couldn't be created");
		return FALSE;
	}
	if (tun_running)
	{	/* a rekey or reauth brought new settings: swap the interface */
		write(wake[1], "x", 1);
		pthread_join(tun_thread, NULL);
		char drain;
		while (read(wake[0], &drain, 1) == 1);
		close(tun_fd);
	}
	tun_fd = fd;
	tun_running = pthread_create(&tun_thread, NULL, tun_loop, NULL) == 0;
	return tun_running;
}

/* ---------- status from the bus ---------- */

static bool on_alert(listener_t *l, ike_sa_t *ike_sa, alert_t alert, va_list args)
{
	const char *why = NULL;
	switch (alert)
	{
		case ALERT_PEER_ADDR_FAILED:
		case ALERT_PEER_INIT_UNREACHABLE:
		case ALERT_RETRANSMIT_SEND_TIMEOUT:
			why = "unreachable: the server didn't answer";
			break;
		case ALERT_LOCAL_AUTH_FAILED:
			why = "auth: the server refused the credentials";
			break;
		case ALERT_PEER_AUTH_FAILED:
			why = "auth: the server's identity couldn't be verified (certificate or ID)";
			break;
		case ALERT_PROPOSAL_MISMATCH_IKE:
		case ALERT_PROPOSAL_MISMATCH_CHILD:
			why = "config: no common algorithms with the server";
			break;
		case ALERT_TS_MISMATCH:
			why = "config: the server refused the traffic selectors";
			break;
		case ALERT_VIP_FAILURE:
			why = "config: the server assigned no virtual IP";
			break;
		case ALERT_KEEP_ON_CHILD_SA_FAILURE:
		case ALERT_INSTALL_CHILD_SA_FAILED:
			why = "the tunnel couldn't be installed";
			break;
		default:
			break;
	}
	if (why)
	{
		status(reported_up ? FOXY_IKE_DOWN : FOXY_IKE_FAILED, why);
	}
	return TRUE;
}

static bool on_child_updown(listener_t *l, ike_sa_t *ike_sa, child_sa_t *child_sa, bool up)
{
	if (up && transport)
	{
		int sv[2];
		if (!l2tp_running && socketpair(AF_UNIX, SOCK_DGRAM, 0, sv) == 0)
		{
			l2tp_c = sv[0];
			l2tp_go = sv[1];
			l2tp_reqid = child_sa->get_reqid(child_sa);
			l2tp_running = pthread_create(&l2tp_thread, NULL, l2tp_loop, NULL) == 0;
		}
		reported_up = TRUE;
		status(FOXY_IKE_UP, "");
		return TRUE;
	}
	if (up)
	{
		if (open_tun(ike_sa))
		{
			reported_up = TRUE;
			status(FOXY_IKE_UP, "");
		}
	}
	return TRUE;
}

static bool on_ike_updown(listener_t *l, ike_sa_t *ike_sa, bool up)
{
	if (!up && reported_up && !stopping)
	{
		status(FOXY_IKE_DOWN, "the IKE session ended");
	}
	return TRUE;
}

static listener_t listener = {
	.alert = on_alert,
	.child_updown = on_child_updown,
	.ike_updown = on_ike_updown,
};

/* ---------- lifecycle ---------- */

extern kernel_ipsec_t *foxy_kernel_ipsec_create(void);
extern kernel_net_t *foxy_kernel_net_create(void);

static void load_system_cas(void)
{
	const char *dir = "/system/etc/security/cacerts";
	DIR *d = opendir(dir);
	struct dirent *ent;
	char path[512];
	int n = 0;
	if (!d)
	{
		return;
	}
	while ((ent = readdir(d)))
	{
		if (ent->d_name[0] == '.')
		{
			continue;
		}
		snprintf(path, sizeof(path), "%s/%s", dir, ent->d_name);
		certificate_t *c = lib->creds->create(lib->creds, CRED_CERTIFICATE, CERT_X509, BUILD_FROM_FILE, path, BUILD_END);
		if (c)
		{
			creds->add_cert(creds, TRUE, c);
			n++;
		}
	}
	closedir(d);
	DBG1(DBG_CFG, "loaded %d system CA certificates", n);
}

int foxy_ike_init(const foxy_ike_callbacks_t *callbacks, int log_level)
{
	static plugin_feature_t features[] = {
		PLUGIN_CALLBACK(kernel_ipsec_register, foxy_kernel_ipsec_create),
			PLUGIN_PROVIDE(CUSTOM, "kernel-ipsec"),
		PLUGIN_CALLBACK(kernel_net_register, foxy_kernel_net_create),
			PLUGIN_PROVIDE(CUSTOM, "kernel-net"),
	};
	cb = *callbacks;
	if (!library_init(NULL, "charon"))
	{
		library_deinit();
		return -1;
	}
	lib->settings->set_int(lib->settings, "charon.plugins.android_log.loglevel", log_level);
	/* apps can't bind 500/4500: random ports, and UDP encapsulation always (no raw ESP) */
	lib->settings->set_int(lib->settings, "charon.port", 0);
	lib->settings->set_int(lib->settings, "charon.port_nat_t", 0);
	lib->settings->set_bool(lib->settings, "charon.initiator_only", TRUE);
	lib->settings->set_bool(lib->settings, "charon.install_virtual_ip", FALSE);
	lib->settings->set_bool(lib->settings, "charon.install_routes", FALSE);
	lib->settings->set_bool(lib->settings, "charon.close_ike_on_child_failure", TRUE);
	/* NAT keepalive while idle only; 45 s keeps typical NAT mappings without waking the radio more often */
	lib->settings->set_int(lib->settings, "charon.keep_alive", 45);
	lib->settings->set_int(lib->settings, "charon.retransmit_tries", 3);
	lib->settings->set_int(lib->settings, "charon.threads", 8);
	lib->settings->set_str(lib->settings, "charon.plugins.socket-default.use_ipv6", "yes");
	lib->settings->set_bool(lib->settings, "charon.plugins.revocation.enable_crl", FALSE);
	if (!libcharon_init() || !libipsec_init())
	{
		libipsec_deinit();
		libcharon_deinit();
		library_deinit();
		return -1;
	}
	lib->plugins->add_static_features(lib->plugins, "foxy", features, countof(features), TRUE, NULL, NULL);
	if (!charon->initialize(charon, PLUGINS))
	{
		libipsec_deinit();
		libcharon_deinit();
		library_deinit();
		return -1;
	}
	lock = mutex_create(MUTEX_TYPE_DEFAULT);
	dns = linked_list_create();
	creds = mem_cred_create();
	lib->credmgr->add_set(lib->credmgr, &creds->set);
	load_system_cas();
	charon->attributes->add_handler(charon->attributes, &attr_handler);
	charon->bus->add_listener(charon->bus, &listener);
	ipsec->processor->register_outbound(ipsec->processor, send_esp, NULL);
	ipsec->processor->register_inbound(ipsec->processor, deliver_plain, NULL);
	charon->receiver->add_esp_cb(charon->receiver, receiver_esp_cb, NULL);
	if (pipe(wake) != 0)
	{
		return -1;
	}
	fcntl(wake[0], F_SETFL, O_NONBLOCK);
	charon->start(charon);
	return 0;
}

static identification_t *id_or_any(const char *s)
{
	return identification_create_from_string((char*)(s && *s ? s : "%any"));
}

int foxy_ike_start(const foxy_ike_profile_t *p)
{
	ike_cfg_create_t ike = {
		.version = p->ikev1 ? IKEV1 : IKEV2,
		.local = "%any",
		.local_port = charon->socket->get_port(charon->socket, FALSE),
		.remote = (char*)p->server,
		.remote_port = 500,
		.force_encap = TRUE,
		.fragmentation = FRAGMENTATION_YES,
	};
	peer_cfg_create_t peer = {
		.cert_policy = CERT_SEND_IF_ASKED,
		.unique = UNIQUE_REPLACE,
		.keyingtries = 1,
		.rekey_time = 36000,
		.jitter_time = 600,
		.over_time = 600,
		/* dead peer detection only after 5 idle minutes (battery); MOBIKE handles network changes */
		.dpd = 300,
	};
	child_cfg_create_t child = {
		.lifetime = { .time = { .life = 10800, .rekey = 9000, .jitter = 300 } },
		.mode = p->transport ? MODE_TRANSPORT : MODE_TUNNEL,
		.dpd_action = ACTION_NONE,
		.close_action = ACTION_NONE,
	};
	ike_cfg_t *ike_cfg;
	peer_cfg_t *peer_cfg;
	child_cfg_t *child_cfg;
	auth_cfg_t *auth;
	identification_t *local, *remote;

	stopping = FALSE;
	reported_up = FALSE;
	transport = p->transport;
	ike_cfg = ike_cfg_create(&ike);
	ike_cfg->add_proposal(ike_cfg, proposal_create_default(PROTO_IKE));
	ike_cfg->add_proposal(ike_cfg, proposal_create_default_aead(PROTO_IKE));
	if (p->ikev1)
	{	/* L2TP/IPsec gateways (Windows RRAS, routers) often still offer only these */
		ike_cfg->add_proposal(ike_cfg, proposal_create_from_string(PROTO_IKE, "aes256-sha1-modp2048"));
		ike_cfg->add_proposal(ike_cfg, proposal_create_from_string(PROTO_IKE, "aes128-sha1-modp1024"));
		ike_cfg->add_proposal(ike_cfg, proposal_create_from_string(PROTO_IKE, "3des-sha1-modp1024"));
	}
	peer_cfg = peer_cfg_create("foxy", ike_cfg, &peer);
	if (!p->transport)
	{
		peer_cfg->add_virtual_ip(peer_cfg, host_create_any(AF_INET));
		peer_cfg->add_virtual_ip(peer_cfg, host_create_any(AF_INET6));
	}

	remote = identification_create_from_string((char*)(p->remote_id && *p->remote_id ? p->remote_id : p->host));
	if (p->psk && *p->psk)
	{
		local = id_or_any(p->local_id);
		auth = auth_cfg_create();
		auth->add(auth, AUTH_RULE_AUTH_CLASS, AUTH_CLASS_PSK);
		auth->add(auth, AUTH_RULE_IDENTITY, local->clone(local));
		peer_cfg->add_auth_cfg(peer_cfg, auth, TRUE);
		auth = auth_cfg_create();
		auth->add(auth, AUTH_RULE_AUTH_CLASS, AUTH_CLASS_PSK);
		/* a PSK gateway often names itself by IP: accept any ID it proves with the key */
		auth->add(auth, AUTH_RULE_IDENTITY, p->remote_id && *p->remote_id ? remote->clone(remote) : id_or_any(NULL));
		peer_cfg->add_auth_cfg(peer_cfg, auth, FALSE);
		/* owned by %any: a key without owners never matches a lookup by the peers' IDs */
		creds->add_shared(creds, shared_key_create(SHARED_IKE, chunk_clone(chunk_from_str((char*)p->psk))),
						  identification_create_from_string("%any"), NULL);
		local->destroy(local);
	}
	else
	{
		local = identification_create_from_string((char*)p->username);
		auth = auth_cfg_create();
		auth->add(auth, AUTH_RULE_AUTH_CLASS, AUTH_CLASS_EAP);
		auth->add(auth, AUTH_RULE_EAP_TYPE, EAP_MSCHAPV2);
		auth->add(auth, AUTH_RULE_IDENTITY, local->clone(local));
		auth->add(auth, AUTH_RULE_EAP_IDENTITY, local->clone(local));
		peer_cfg->add_auth_cfg(peer_cfg, auth, TRUE);
		auth = auth_cfg_create();
		auth->add(auth, AUTH_RULE_AUTH_CLASS, AUTH_CLASS_PUBKEY);
		auth->add(auth, AUTH_RULE_IDENTITY, remote->clone(remote));
		peer_cfg->add_auth_cfg(peer_cfg, auth, FALSE);
		creds->add_shared(creds, shared_key_create(SHARED_EAP, chunk_clone(chunk_from_str((char*)p->password))),
						  local->clone(local), NULL);
		local->destroy(local);
	}
	remote->destroy(remote);

	child_cfg = child_cfg_create("foxy", &child);
	if (p->ikev1)
	{	/* L2TP/IPsec gateways don't do PFS: a DH group in the first proposal puts a KE into Quick Mode, which
		 * they answer with NO_PROPOSAL_CHOSEN. Only proposals without one. */
		child_cfg->add_proposal(child_cfg, proposal_create_from_string(PROTO_ESP, "aes256gcm16"));
		child_cfg->add_proposal(child_cfg, proposal_create_from_string(PROTO_ESP, "aes256-sha256"));
		child_cfg->add_proposal(child_cfg, proposal_create_from_string(PROTO_ESP, "aes256-sha1"));
		child_cfg->add_proposal(child_cfg, proposal_create_from_string(PROTO_ESP, "aes128-sha1"));
		child_cfg->add_proposal(child_cfg, proposal_create_from_string(PROTO_ESP, "3des-sha1"));
	}
	else
	{
		child_cfg->add_proposal(child_cfg, proposal_create_default_aead(PROTO_ESP));
		child_cfg->add_proposal(child_cfg, proposal_create_default(PROTO_ESP));
	}
	if (p->transport)
	{	/* L2TP/IPsec: just UDP 1701 between the two hosts */
		child_cfg->add_traffic_selector(child_cfg, TRUE, traffic_selector_create_dynamic(IPPROTO_UDP, 1701, 1701));
		child_cfg->add_traffic_selector(child_cfg, FALSE, traffic_selector_create_dynamic(IPPROTO_UDP, 1701, 1701));
	}
	else
	{
		child_cfg->add_traffic_selector(child_cfg, TRUE, traffic_selector_create_dynamic(0, 0, 65535));
		child_cfg->add_traffic_selector(child_cfg, FALSE,
			traffic_selector_create_from_cidr("0.0.0.0/0", 0, 0, 65535));
		child_cfg->add_traffic_selector(child_cfg, FALSE,
			traffic_selector_create_from_cidr("::/0", 0, 0, 65535));
	}
	peer_cfg->add_child_cfg(peer_cfg, child_cfg->get_ref(child_cfg));
	/* async: the bus listener reports up or failure */
	charon->controller->initiate(charon->controller, peer_cfg, child_cfg, NULL, NULL, 0, 0, FALSE);
	return 0;
}

void foxy_ike_network_changed(void)
{
	/* MOBIKE (or a reconnect) moves the IKE_SA to the new path */
	charon->kernel->roam(charon->kernel, TRUE);
}

#define STEP(x) __android_log_print(ANDROID_LOG_DEBUG, "foxyike", "stop: %s", x)

void foxy_ike_stop(void)
{
	stopping = TRUE;
	STEP("begin");
	if (tun_running)
	{
		write(wake[1], "x", 1);
		pthread_join(tun_thread, NULL);
		tun_running = FALSE;
	}
	if (l2tp_running)
	{
		shutdown(l2tp_c, SHUT_RDWR);
		STEP("join l2tp");
		pthread_join(l2tp_thread, NULL);
		l2tp_running = FALSE;
	}
	if (l2tp_c >= 0)
	{
		close(l2tp_c);
		l2tp_c = -1;
	}
	if (l2tp_go >= 0)
	{
		close(l2tp_go);
		l2tp_go = -1;
	}
	charon->bus->remove_listener(charon->bus, &listener);
	charon->attributes->remove_handler(charon->attributes, &attr_handler);
	charon->receiver->del_esp_cb(charon->receiver, receiver_esp_cb);
	ipsec->processor->unregister_outbound(ipsec->processor, send_esp);
	ipsec->processor->unregister_inbound(ipsec->processor, deliver_plain);
	/* charon first: its shutdown sends the DELETEs, then cancels the worker threads (libipsec's processor job
	 * among them); libipsec after that, or a cancelled job unlocks its destroyed mutex. Not an early
	 * processor->cancel: the DELETEs would then wait for a sender thread that is gone. */
	STEP("deinit");
	lib->credmgr->remove_set(lib->credmgr, &creds->set);
	creds->destroy(creds);
	libcharon_deinit();
	libipsec_deinit();
	library_deinit();
	STEP("done");
	if (tun_fd >= 0)
	{
		close(tun_fd);
		tun_fd = -1;
	}
	dns->destroy_offset(dns, offsetof(host_t, destroy));
	lock->destroy(lock);
	close(wake[0]);
	close(wake[1]);
	wake[0] = wake[1] = -1;
}

/* JNA entry points with plain arguments (no structs to mirror in Kotlin) */
int foxy_ike_open(int (*protect)(int), int (*open_tun)(const char*), void (*status_cb)(int, const char*), int log_level)
{
	foxy_ike_callbacks_t c = { .protect = protect, .open_tun = open_tun, .status = status_cb };
	return foxy_ike_init(&c, log_level);
}

int foxy_ike_connect(const char *server, const char *host, const char *username, const char *password,
					 const char *psk, const char *remote_id, const char *local_id, int ikev1, int transport)
{
	foxy_ike_profile_t p = {
		.server = server, .host = host, .username = username, .password = password, .psk = psk,
		.remote_id = remote_id, .local_id = local_id, .ikev1 = ikev1, .transport = transport,
	};
	return foxy_ike_start(&p);
}
