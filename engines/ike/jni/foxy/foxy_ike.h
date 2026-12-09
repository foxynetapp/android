/* Foxy's IKE runner (libfoxyike.so), called from Kotlin through JNA. GPLv3. */
#ifndef FOXY_IKE_H_
#define FOXY_IKE_H_

enum { FOXY_IKE_UP = 1, FOXY_IKE_FAILED = 2, FOXY_IKE_DOWN = 3 };

typedef struct {
	/* VpnService.protect: 1 on success */
	int (*protect)(int fd);
	/* builds the VPN interface from lines "addr a/len", "route a/len", "dns ip", "mtu n"; returns its fd or -1 */
	int (*open_tun)(const char *spec);
	/* FOXY_IKE_UP, FOXY_IKE_FAILED (before up) or FOXY_IKE_DOWN (after), with a reason "kind: text" */
	void (*status)(int code, const char *text);
} foxy_ike_callbacks_t;

typedef struct {
	const char *server;    /* IP literal, resolved outside the tunnel */
	const char *host;      /* the profile's host: the default remote ID */
	const char *username;
	const char *password;
	const char *psk;       /* non-empty: PSK authentication */
	const char *remote_id;
	const char *local_id;
	int ikev1;             /* L2TP/IPsec */
	int transport;         /* L2TP/IPsec: transport mode, UDP 1701 */
} foxy_ike_profile_t;

int foxy_protect(int fd);
int foxy_ike_init(const foxy_ike_callbacks_t *callbacks, int log_level);
int foxy_ike_start(const foxy_ike_profile_t *profile);
void foxy_ike_network_changed(void);
void foxy_ike_stop(void);

#endif
