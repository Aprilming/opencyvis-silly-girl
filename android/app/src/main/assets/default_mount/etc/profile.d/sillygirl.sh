# SillyGirl shell configuration
# Loaded by /etc/profile via the profile.d mechanism (login shells only).

export PS1='\u@sillygirl:\w\$ '
export HISTFILE="$HOME/.ash_history"
export HISTSIZE=1000
export ENV="$HOME/.ashrc"
export PAGER=less

# PRoot's link2symlink extension creates .l2s.* sentinel files alongside
# every hardlinked file. uv's default `hardlink` mode tries to re-link these
# sentinels when populating site-packages, which PRoot rejects with EPERM.
export UV_LINK_MODE=symlink

# Git creates objects with link(), which link2symlink turns into .l2s.*
# sentinels inside .git/objects. Keep Git on rename() instead.
export GIT_CONFIG_COUNT="${GIT_CONFIG_COUNT:-1}"
export GIT_CONFIG_KEY_0="${GIT_CONFIG_KEY_0:-core.createObject}"
export GIT_CONFIG_VALUE_0="${GIT_CONFIG_VALUE_0:-rename}"
