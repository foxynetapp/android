/*
 * Foxy's kernel_net for Android: apps can't read or change routes or addresses, and VpnService owns the
 * interface. The source address for a destination is what a protected (non-VPN) UDP socket picks; virtual IPs
 * and routes are applied by the VPN interface, so installing them here only succeeds.
 *
 * Copyright (C) FoxyNet contributors. GPLv3.
 */

#include <errno.h>
#include <string.h>
#include <unistd.h>
#include <sys/socket.h>

#include <library.h>
#include <daemon.h>
#include <kernel/kernel_net.h>
#include <threading/mutex.h>

#include "foxy_ike.h"

typedef struct {
	kernel_net_t public;
	mutex_t *mutex;
	host_t *last_src;
} private_net_t;

METHOD(kernel_net_t, get_features, kernel_feature_t, private_net_t *this)
{
	return 0;
}

METHOD(kernel_net_t, get_source_addr, host_t*, private_net_t *this, host_t *dest, host_t *src)
{
	union { struct sockaddr sa; struct sockaddr_in in; struct sockaddr_in6 in6; } addr;
	socklen_t len;
	host_t *h = NULL;
	int fd;

	fd = socket(dest->get_family(dest), SOCK_DGRAM, 0);
	if (fd < 0)
	{
		return NULL;
	}
	/* protected: the route lookup must use the physical network, not the VPN */
	if (foxy_protect(fd) == 1 && connect(fd, dest->get_sockaddr(dest), *dest->get_sockaddr_len(dest)) == 0)
	{
		len = sizeof(addr);
		if (getsockname(fd, &addr.sa, &len) == 0)
		{
			h = host_create_from_sockaddr(&addr.sa);
			if (h)
			{
				h->set_port(h, 0);
			}
		}
	}
	close(fd);
	if (h)
	{
		this->mutex->lock(this->mutex);
		DESTROY_IF(this->last_src);
		this->last_src = h->clone(h);
		this->mutex->unlock(this->mutex);
	}
	return h;
}

METHOD(kernel_net_t, get_nexthop, host_t*, private_net_t *this, host_t *dest, int prefix, host_t *src, char **iface)
{
	return NULL;
}

METHOD(kernel_net_t, get_interface, bool, private_net_t *this, host_t *host, char **name)
{
	bool mine;
	this->mutex->lock(this->mutex);
	mine = this->last_src && host->ip_equals(host, this->last_src);
	this->mutex->unlock(this->mutex);
	if (mine && name)
	{
		*name = strdup("foxy");
	}
	return mine;
}

METHOD(kernel_net_t, create_address_enumerator, enumerator_t*, private_net_t *this, kernel_address_type_t which)
{
	return enumerator_create_empty();
}

METHOD(kernel_net_t, create_local_subnet_enumerator, enumerator_t*, private_net_t *this)
{
	return enumerator_create_empty();
}

METHOD(kernel_net_t, add_ip, status_t, private_net_t *this, host_t *vip, int prefix, char *iface)
{
	return SUCCESS;
}

METHOD(kernel_net_t, del_ip, status_t, private_net_t *this, host_t *vip, int prefix, bool wait)
{
	return SUCCESS;
}

METHOD(kernel_net_t, add_route, status_t, private_net_t *this, chunk_t dst, uint8_t len, host_t *gw, host_t *src,
	   char *ifname, bool pass)
{
	return SUCCESS;
}

METHOD(kernel_net_t, del_route, status_t, private_net_t *this, chunk_t dst, uint8_t len, host_t *gw, host_t *src,
	   char *ifname, bool pass)
{
	return SUCCESS;
}

METHOD(kernel_net_t, destroy, void, private_net_t *this)
{
	DESTROY_IF(this->last_src);
	this->mutex->destroy(this->mutex);
	free(this);
}

kernel_net_t *foxy_kernel_net_create(void)
{
	private_net_t *this;
	INIT(this,
		.public = {
			.get_features = _get_features,
			.get_source_addr = _get_source_addr,
			.get_nexthop = _get_nexthop,
			.get_interface = _get_interface,
			.create_address_enumerator = _create_address_enumerator,
			.create_local_subnet_enumerator = _create_local_subnet_enumerator,
			.add_ip = _add_ip,
			.del_ip = _del_ip,
			.add_route = _add_route,
			.del_route = _del_route,
			.destroy = _destroy,
		},
		.mutex = mutex_create(MUTEX_TYPE_DEFAULT),
	);
	return &this->public;
}
