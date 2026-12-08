#include <cstring>
#include <fcntl.h>
#include <unistd.h>
#include <cstdio>
#include "cgroup.h"

namespace cgroup {
    bool switch_cgroup(const char *cgroup, int pid) {
        char buf[1024];
        snprintf(buf, sizeof(buf), "%s/cgroup.procs", cgroup);
        if (access(buf, F_OK) != 0)
            return false;
        int fd = open(buf, O_WRONLY | O_APPEND | O_CLOEXEC);
        if (fd == -1)
            return false;
        snprintf(buf, sizeof(buf), "%d\n", pid);
        ssize_t len = static_cast<ssize_t>(strlen(buf));
        ssize_t c = write(fd, buf, static_cast<size_t>(len));
        close(fd);
        return c == len;
    }
}
